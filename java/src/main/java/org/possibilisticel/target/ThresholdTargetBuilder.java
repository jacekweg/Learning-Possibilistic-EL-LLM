package org.possibilisticel.target;

import org.possibilisticel.cli.Arguments;
import org.possibilisticel.io.ArtifactFiles;
import org.possibilisticel.io.OntologyLoader;
import org.possibilisticel.queries.QueryPool;
import org.possibilisticel.queries.QueryPoolGenerator.PoolKind;
import org.possibilisticel.queries.QueryRecord;
import org.semanticweb.elk.owlapi.ElkReasonerFactory;
import org.semanticweb.owlapi.formats.RDFXMLDocumentFormat;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLDeclarationAxiom;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLOntologyManager;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;
import org.semanticweb.owlapi.reasoner.OWLReasoner;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Builds a target ontology at each threshold from the model's scores for one dataset */
public final class ThresholdTargetBuilder {
    private ThresholdTargetBuilder() {
    }

    public static void run(String[] rawArgs) throws Exception {
        Arguments args = Arguments.parse(rawArgs);
        args.allowOnly("ontology", "scored-pool", "scores", "output-dir", "n", "levels", "overwrite");
        Path sourceOntologyPath = args.requirePath("ontology");
        Path scoredPoolPath = args.requirePath("scored-pool");
        Path scoresPath = args.requirePath("scores");
        Path outputDirectory = args.requirePath("output-dir");
        double n = args.getDouble("n", 1.0);
        if (!Double.isFinite(n) || n <= 0.0) {
            throw new IllegalArgumentException("--n must be positive and finite, got " + n);
        }
        List<Double> levels = parseLevels(args.getCsv("levels", "0.75,0.50,0.25"));

        if (ArtifactFiles.directoryHasEntries(outputDirectory) && !args.overwrite()) {
            throw new IllegalArgumentException(
                    "Output directory is not empty; pass --overwrite to replace target files: " + outputDirectory);
        }
        Files.createDirectories(outputDirectory);

        List<QueryRecord> scoredPool = QueryPool.read(scoredPoolPath);
        if (scoredPool.isEmpty() || scoredPool.get(0).poolKind() != PoolKind.SCORED) {
            throw new IllegalArgumentException("Target construction requires a nonempty scored pool");
        }
        QueryScores scores = QueryScores.read(scoresPath);
        scores.requireMatchingIds(scoredPool);

        // take the vocabulary from the original ontology and choose axioms using only the scores
        OWLOntology source = OntologyLoader.load(sourceOntologyPath);
        OWLOntologyManager manager = source.getOWLOntologyManager();
        OWLDataFactory dataFactory = manager.getOWLDataFactory();
        Set<OWLDeclarationAxiom> declarations = completeSignatureDeclarations(source, scoredPool);

        String ontologyName = scoredPool.get(0).dataset();
        OWLOntology targetAtHigherLevel = null;
        List<Map<String, Object>> cutReports = new ArrayList<>();

        for (double level : levels) {
            List<OWLSubClassOfAxiom> rawCut = selectInclusions(scoredPool, scores, n, level, dataFactory);
            Set<OWLSubClassOfAxiom> normalized = ELRhsNormalizer.normalize(rawCut, dataFactory);
            IRI targetIri = IRI.create("urn:possibilistic-el:target:" + safeName(ontologyName) + ":" + levelToken(level));
            OWLOntology target = manager.createOntology(targetIri);
            manager.addAxioms(target, declarations);
            manager.addAxioms(target, normalized);

            if (!checkNormalizationEquivalence(manager, declarations, rawCut, target)) {
                throw new IllegalStateException("EL-right-hand normalization changed semantics at alpha=" + level);
            }
            if (targetAtHigherLevel != null && !entails(target, targetAtHigherLevel)) {
                throw new IllegalStateException("Target at alpha=" + level + " does not entail the preceding target");
            }
            targetAtHigherLevel = target;

            Path targetPath = outputDirectory.resolve("target_alpha_" + levelToken(level) + ".owl");
            manager.saveOntology(target, new RDFXMLDocumentFormat(), IRI.create(targetPath.toUri()));

            Map<String, Object> cutReport = new LinkedHashMap<>();
            cutReport.put("alpha", level);
            cutReport.put("raw_cut_size", rawCut.size());
            cutReports.add(cutReport);
        }

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("dataset", ontologyName);
        report.put("source_ontology_sha256", ArtifactFiles.sha256(sourceOntologyPath));
        report.put("scored_pool_sha256", ArtifactFiles.sha256(scoredPoolPath));
        report.put("scores_sha256", ArtifactFiles.sha256(scoresPath));
        report.put("n", n);
        report.put("cuts", cutReports);
        ArtifactFiles.writeJson(outputDirectory.resolve("targets_report.json"), report);
        System.out.println("Built " + levels.size() + " targets for " + ontologyName + " in " + outputDirectory);
    }

    /** The raw cut includes only axioms whose own necessity scores meet the threshold */
    private static List<OWLSubClassOfAxiom> selectInclusions(
            List<QueryRecord> queries, QueryScores scores, double n, double level, OWLDataFactory dataFactory) {
        List<OWLSubClassOfAxiom> selected = new ArrayList<>();
        for (QueryRecord query : queries) {
            double probabilityYes = scores.yesProbabilityById().get(query.axiomId());
            if (PossibilityTransform.necessity(probabilityYes, n) >= level) {
                selected.add(query.toAxiom(dataFactory));
            }
        }
        return selected;
    }

    /** Sorts thresholds from highest to lowest so we can check that each target entails the previous one */
    public static List<Double> parseLevels(List<String> values) {
        List<Double> levels = values.stream().map(Double::parseDouble).distinct()
                .sorted(Comparator.reverseOrder()).toList();
        if (levels.isEmpty()) {
            throw new IllegalArgumentException("At least one threshold level is required");
        }
        for (double level : levels) {
            if (!Double.isFinite(level) || level <= 0.0 || level > 1.0) {
                throw new IllegalArgumentException("Each level must be in (0, 1], got " + level);
            }
        }
        return levels;
    }

    private static boolean equivalent(OWLOntology first, OWLOntology second) {
        return entails(first, second) && entails(second, first);
    }

    private static boolean entails(OWLOntology premises, OWLOntology conclusions) {
        OWLReasoner reasoner = new ElkReasonerFactory().createReasoner(premises);
        try {
            return entailsLogicalAxioms(conclusions, reasoner::isEntailed);
        } finally {
            reasoner.dispose();
        }
    }

    static Set<OWLDeclarationAxiom> completeSignatureDeclarations(OWLOntology source, List<QueryRecord> queries) {
        var classes = OntologyLoader.classesByIri(source);
        var roles = OntologyLoader.rolesByIri(source);
        requireQueriesWithinSignature(queries, classes.keySet(), roles.keySet());

        var dataFactory = source.getOWLOntologyManager().getOWLDataFactory();
        Set<OWLDeclarationAxiom> declarations = new LinkedHashSet<>();
        classes.values().forEach(c -> declarations.add(dataFactory.getOWLDeclarationAxiom(c)));
        roles.values().forEach(r -> declarations.add(dataFactory.getOWLDeclarationAxiom(r)));
        return declarations;
    }

    public static boolean checkNormalizationEquivalence(OWLOntologyManager manager,
                                                        Set<OWLDeclarationAxiom> declarations,
                                                        List<OWLSubClassOfAxiom> selected,
                                                        OWLOntology normalizedTarget) throws Exception {
        OWLOntology rawCut = manager.createOntology();
        try {
            manager.addAxioms(rawCut, declarations);
            manager.addAxioms(rawCut, new LinkedHashSet<>(selected));
            return equivalent(normalizedTarget, rawCut);
        } finally {
            manager.removeOntology(rawCut);
        }
    }

    public static boolean entailsLogicalAxioms(
            OWLOntology conclusions,
            Predicate<OWLAxiom> entailment) {
        return conclusions.logicalAxioms().allMatch(entailment);
    }

    private static void requireQueriesWithinSignature(List<QueryRecord> records, Set<String> classes, Set<String> roles) {
        for (QueryRecord record : records) {
            if (!classes.containsAll(record.lhsClassIris()) || !classes.containsAll(record.rhsClassIris())) {
                throw new IllegalArgumentException("Classes in the scored pool are outside the source signature for "
                        + record.axiomId());
            }
            if ((record.lhsPropertyIri() != null && !roles.contains(record.lhsPropertyIri()))
                    || (record.rhsPropertyIri() != null && !roles.contains(record.rhsPropertyIri()))) {
                throw new IllegalArgumentException("A role in the scored pool is outside the source signature for "
                        + record.axiomId());
            }
        }
    }

    public static String levelToken(double level) {
        String plain = java.math.BigDecimal.valueOf(level).stripTrailingZeros().toPlainString();
        return plain.replace('-', 'm').replace('.', 'p');
    }

    private static String safeName(String value) {
        return value.replaceAll("[^A-Za-z0-9._-]", "_");
    }

}
