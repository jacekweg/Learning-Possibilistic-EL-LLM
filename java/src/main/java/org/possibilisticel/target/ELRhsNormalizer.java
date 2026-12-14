package org.possibilisticel.target;

import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLClassExpression;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Combines inclusions like A ⊑ B and A ⊑ C into a single axiom A ⊑ B ⊓ C */
public final class ELRhsNormalizer {
    private ELRhsNormalizer() {
    }

    public static Set<OWLSubClassOfAxiom> normalizedUnion(
            Collection<OWLSubClassOfAxiom> first, Collection<OWLSubClassOfAxiom> second, OWLDataFactory dataFactory) {
        Set<OWLSubClassOfAxiom> union = new LinkedHashSet<>(first);
        union.addAll(second);
        return normalize(union, dataFactory);
    }

    public static Set<OWLSubClassOfAxiom> normalize(
            Collection<OWLSubClassOfAxiom> axioms, OWLDataFactory dataFactory) {
        Map<OWLClass, Set<OWLClassExpression>> superclassesBySubclass = new TreeMap<>(
                Comparator.comparing(value -> value.getIRI().toString()));
        for (OWLSubClassOfAxiom axiom : axioms) {
            if (axiom.getSubClass().isAnonymous()) {
                throw new IllegalArgumentException("Axiom is not EL_rhs: anonymous left side " + axiom);
            }
            superclassesBySubclass.computeIfAbsent(axiom.getSubClass().asOWLClass(), ignored -> new LinkedHashSet<>())
                    .add(axiom.getSuperClass());
        }

        Set<OWLSubClassOfAxiom> normalized = new LinkedHashSet<>();
        for (Map.Entry<OWLClass, Set<OWLClassExpression>> entry : superclassesBySubclass.entrySet()) {
            Set<OWLClassExpression> superclasses = entry.getValue();
            OWLClassExpression combinedSuperclass = superclasses.size() == 1
                    ? superclasses.iterator().next() : dataFactory.getOWLObjectIntersectionOf(superclasses);
            normalized.add(dataFactory.getOWLSubClassOfAxiom(entry.getKey(), combinedSuperclass));
        }
        return normalized;
    }
}
