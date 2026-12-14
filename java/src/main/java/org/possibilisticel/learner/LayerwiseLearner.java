package org.possibilisticel.learner;

import org.exactlearner.engine.ELEngine;
import org.exactlearner.learner.Learner;
import org.exactlearner.utils.Metrics;
import org.possibilisticel.io.OntologyLoader;
import org.possibilisticel.target.ELRhsNormalizer;
import org.semanticweb.owlapi.manchestersyntax.renderer.ManchesterOWLSyntaxOWLObjectRendererImpl;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLClassExpression;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLDeclarationAxiom;
import org.semanticweb.owlapi.model.OWLObjectIntersectionOf;
import org.semanticweb.owlapi.model.OWLObjectSomeValuesFrom;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/** Learns one provisional layer, testing each hypothesis on a fresh sample of queries */
public final class LayerwiseLearner {
    public static final int MAX_REFINEMENTS = 1000;
    // a test stops early if it finds a counterexample
    public static final int SAMPLES_PER_TEST = 231;

    private final OWLOntology targetOntology;
    private final IntFunction<Supplier<OWLSubClassOfAxiom>> samplesForTest;
    private final OWLDataFactory dataFactory;
    private final Set<OWLDeclarationAxiom> declarations;
    private final List<OWLClass> classes;

    public LayerwiseLearner(
            OWLOntology targetOntology,
            IntFunction<Supplier<OWLSubClassOfAxiom>> samplesForTest) {
        this.targetOntology = Objects.requireNonNull(targetOntology);
        this.samplesForTest = Objects.requireNonNull(samplesForTest);
        this.dataFactory = targetOntology.getOWLOntologyManager().getOWLDataFactory();
        this.declarations = OntologySnapshots.declarations(targetOntology);
        this.classes = List.copyOf(OntologyLoader.classesByIri(targetOntology).values());
        validateTarget();
    }

    public Result learn() {
        Map<OWLClass, OWLSubClassOfAxiom> refinementsByClass = new LinkedHashMap<>();

        try (var target = new ElkOracle(targetOntology)) {
            Set<OWLSubClassOfAxiom> initialAxioms = initialHypothesis(target);
            target.requireEntails(initialAxioms, "The target does not entail this initial axiom");

            Set<OWLSubClassOfAxiom> currentAxioms = initialAxioms;
            try (var hypothesis = new ElkOracle(OntologySnapshots.create(declarations, currentAxioms))) {
                for (int testIndex = 0; ; testIndex++) {
                    var counterexample = findCounterexample(target, hypothesis, samplesForTest.apply(testIndex));
                    if (counterexample.isEmpty()) {
                        return new Result(true, currentAxioms, testIndex);
                    }
                    if (testIndex == MAX_REFINEMENTS) {
                        return new Result(false, currentAxioms, testIndex);
                    }

                    var refinement = refine(counterexample.get(), refinementsByClass, target.engine, hypothesis.engine);
                    refinementsByClass.put(refinement.getSubClass().asOWLClass(), refinement);
                    var updatedAxioms = ELRhsNormalizer.normalizedUnion(initialAxioms, refinementsByClass.values(), dataFactory);

                    // the update must stay sound and still entail both the old axioms and the new refinement
                    target.requireEntails(updatedAxioms, "The target does not entail this updated axiom");
                    hypothesis.replaceOntology(OntologySnapshots.create(declarations, updatedAxioms));
                    hypothesis.requireEntails(currentAxioms, "Updated hypothesis lost a previous axiom");
                    if (!hypothesis.entails(refinement)) {
                        throw new IllegalStateException("Updated hypothesis does not entail its accepted refinement");
                    }
                    currentAxioms = updatedAxioms;
                }
            }
        }
    }

    /** Starts with all the atomic inclusions that follow from the target */
    private Set<OWLSubClassOfAxiom> initialHypothesis(ElkOracle target) {
        Set<OWLSubClassOfAxiom> accepted = new LinkedHashSet<>();
        for (OWLClass left : classes) {
            for (OWLClass right : classes) {
                OWLSubClassOfAxiom query = dataFactory.getOWLSubClassOfAxiom(left, right);
                if (target.entails(query)) {
                    accepted.add(query);
                }
            }
        }
        return Set.copyOf(ELRhsNormalizer.normalize(accepted, dataFactory));
    }

    private static Optional<OWLSubClassOfAxiom> findCounterexample(
            ElkOracle target, ElkOracle hypothesis, Supplier<OWLSubClassOfAxiom> samples) {
        for (int draw = 0; draw < SAMPLES_PER_TEST; draw++) {
            OWLSubClassOfAxiom query = Objects.requireNonNull(samples.get(), "QuerySampler returned null");
            boolean targetEntails = target.entails(query);
            boolean hypothesisEntails = hypothesis.entails(query);
            if (hypothesisEntails && !targetEntails) {
                throw new IllegalStateException("Only the hypothesis entails this sampled query: " + query);
            }
            if (targetEntails && !hypothesisEntails) {
                return Optional.of(query);
            }
        }
        return Optional.empty();
    }

    /** Combines refinements for the same class by taking the conjunction of their right sides */
    private OWLSubClassOfAxiom refine(
            OWLSubClassOfAxiom counterexample, Map<OWLClass, OWLSubClassOfAxiom> refinementsByClass,
            ELEngine target, ELEngine hypothesis) {
        Set<OWLClass> mergedClasses = new LinkedHashSet<>();
        var refinement = essentialize(counterexample, true, target, hypothesis);
        while (true) {
            OWLClass left = refinement.getSubClass().asOWLClass();
            OWLSubClassOfAxiom previous = refinementsByClass.get(left);
            if (previous == null) {
                return refinement;
            }
            if (!mergedClasses.add(left)) {
                throw new IllegalStateException("Refinement revisited the same class while merging inclusions: " + left);
            }

            Set<OWLClassExpression> conjuncts = new LinkedHashSet<>(previous.getSuperClass().asConjunctSet());
            conjuncts.addAll(refinement.getSuperClass().asConjunctSet());
            var merged = dataFactory.getOWLSubClassOfAxiom(left, dataFactory.getOWLObjectIntersectionOf(conjuncts));
            refinement = essentialize(merged, false, target, hypothesis);

            // if the class on the left changed, check whether it already has a refinement
            if (left.equals(refinement.getSubClass().asOWLClass())) {
                return refinement;
            }
        }
    }

    /** Call decompose() only for new counterexamples and skip it when refining combined axioms */
    private static OWLSubClassOfAxiom essentialize(
            OWLSubClassOfAxiom candidate, boolean decomposeSample, ELEngine target, ELEngine hypothesis) {
        var metrics = new Metrics(new ManchesterOWLSyntaxOWLObjectRendererImpl());
        var learner = new Learner(target, hypothesis, metrics);
        OWLSubClassOfAxiom axiom = candidate;
        try {
            if (decomposeSample) {
                axiom = learner.decompose(axiom.getSubClass(), axiom.getSuperClass());
            }
            axiom = learner.decomposeRight(axiom.getSubClass().asOWLClass(), axiom.getSuperClass());
            axiom = learner.saturateRight(axiom.getSubClass().asOWLClass(), axiom.getSuperClass());
            axiom = learner.decomposeRight(axiom.getSubClass().asOWLClass(), axiom.getSuperClass());
            axiom = learner.mergeRight(axiom.getSubClass().asOWLClass(), axiom.getSuperClass());
        } catch (Exception exception) {
            throw new IllegalStateException("Refinement failed for " + candidate, exception);
        }

        if (!target.entailed(axiom) || hypothesis.entailed(axiom)) {
            throw new IllegalStateException("Refinement is no longer a counterexample: " + axiom);
        }
        return axiom;
    }

    private void validateTarget() {
        Set<OWLSubClassOfAxiom> targetAxioms = OntologySnapshots.targetInclusions(targetOntology);
        for (OWLSubClassOfAxiom axiom : targetAxioms) {
            axiom.getSuperClass().nestedClassExpressions().forEach(expression -> {
                if (expression instanceof OWLClass name && !name.isOWLNothing()
                        || expression instanceof OWLObjectIntersectionOf
                        || expression instanceof OWLObjectSomeValuesFrom some && !some.getProperty().isAnonymous()) {
                    return;
                }
                throw new IllegalArgumentException("Unsupported EL right-hand side: " + expression);
            });
        }

        Set<OWLSubClassOfAxiom> normalized = ELRhsNormalizer.normalize(targetAxioms, dataFactory);
        if (!normalized.equals(targetAxioms)) {
            throw new IllegalArgumentException(
                    "Expected at most one target inclusion for each class on the left");
        }
    }

    public record Result(boolean completed, Set<OWLSubClassOfAxiom> provisionalAxioms,
                         int acceptedRefinements) {
        public Result {
            provisionalAxioms = Set.copyOf(provisionalAxioms);
        }
    }

    /** Caches ELK answers until the ontology changes */
    private static final class ElkOracle implements AutoCloseable {
        private ELEngine engine;
        private final Map<OWLSubClassOfAxiom, Boolean> answers = new HashMap<>();

        ElkOracle(OWLOntology ontology) {
            engine = new ELEngine(ontology);
        }

        boolean entails(OWLSubClassOfAxiom axiom) {
            return answers.computeIfAbsent(axiom, engine::entailed);
        }

        void requireEntails(Collection<OWLSubClassOfAxiom> axioms, String error) {
            for (OWLSubClassOfAxiom axiom : axioms) {
                if (!entails(axiom)) {
                    throw new IllegalStateException(error + ": " + axiom);
                }
            }
        }

        void replaceOntology(OWLOntology ontology) {
            ELEngine next = new ELEngine(ontology);
            engine.disposeOfReasoner();
            engine = next;
            answers.clear();
        }

        @Override
        public void close() {
            engine.disposeOfReasoner();
        }
    }
}
