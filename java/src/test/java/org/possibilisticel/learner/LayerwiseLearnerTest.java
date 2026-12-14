package org.possibilisticel.learner;

import org.junit.jupiter.api.Test;
import org.possibilisticel.target.ELRhsNormalizer;
import org.semanticweb.elk.owlapi.ElkReasonerFactory;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LayerwiseLearnerTest {
    private final OWLDataFactory factory = OWLManager.getOWLDataFactory();
    private final OWLClass a = factory.getOWLClass(IRI.create("urn:test#A"));
    private final OWLClass b = factory.getOWLClass(IRI.create("urn:test#B"));
    private final OWLClass c = factory.getOWLClass(IRI.create("urn:test#C"));

    @Test
    void initialHypothesisContainsAllAtomicConsequences() {
        var target = OntologySnapshots.create(Set.of(
                factory.getOWLSubClassOfAxiom(a, b), factory.getOWLSubClassOfAxiom(b, c)));
        var query = factory.getOWLSubClassOfAxiom(a, c);
        var result = new LayerwiseLearner(target, index -> () -> query).learn();

        assertEquals(0, result.acceptedRefinements());
        assertEquals(Set.of(factory.getOWLSubClassOfAxiom(a, factory.getOWLObjectIntersectionOf(a, b, c)),
                factory.getOWLSubClassOfAxiom(b, factory.getOWLObjectIntersectionOf(b, c)),
                factory.getOWLSubClassOfAxiom(c, c)),
                result.provisionalAxioms());
    }

    private OWLSubClassOfAxiom restriction(String role, OWLClass filler) {
        var property = factory.getOWLObjectProperty(IRI.create("urn:test#" + role));
        return factory.getOWLSubClassOfAxiom(a, factory.getOWLObjectSomeValuesFrom(property, filler));
    }

    @Test
    void refiningTheSameClassPreservesEarlierRestrictions() {
        var queries = List.of(restriction("r", b), restriction("s", c), restriction("t", c));
        var target = OntologySnapshots.create(ELRhsNormalizer.normalize(queries, factory));

        int[] draws = new int[4];
        var result = new LayerwiseLearner(target, index -> () -> {
            draws[index]++;
            return queries.get(Math.min(index, 2));
        }).learn();

        assertTrue(result.completed());
        assertEquals(3, result.acceptedRefinements());
        assertArrayEquals(new int[]{1, 1, 1, 231}, draws);
        assertEquals(1, result.provisionalAxioms().stream().filter(q -> q.getSubClass().equals(a)).count());
        var learned = OntologySnapshots.create(result.provisionalAxioms());
        var reasoner = new ElkReasonerFactory().createReasoner(learned);
        try {
            for (var query : queries) {
                assertTrue(reasoner.isEntailed(query));
            }
        } finally {
            reasoner.dispose();
        }
    }

    @Test
    void cumulativeHypothesisCombinesBothLayers() {
        var high = factory.getOWLSubClassOfAxiom(a, b);
        var low = factory.getOWLSubClassOfAxiom(a, c);
        var cumulative = ELRhsNormalizer.normalizedUnion(Set.of(high), Set.of(low), factory);
        assertEquals(Set.of(factory.getOWLSubClassOfAxiom(a, factory.getOWLObjectIntersectionOf(b, c))),
                cumulative);
    }
}
