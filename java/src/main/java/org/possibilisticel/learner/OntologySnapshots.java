package org.possibilisticel.learner;

import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.AxiomType;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLDeclarationAxiom;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLOntologyCreationException;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

final class OntologySnapshots {
    private OntologySnapshots() {
    }

    static OWLOntology create(Collection<? extends OWLAxiom> axioms) {
        try {
            var manager = OWLManager.createOWLOntologyManager();
            OWLOntology ontology = manager.createOntology();
            manager.addAxioms(ontology, new LinkedHashSet<>(axioms));
            return ontology;
        } catch (OWLOntologyCreationException exception) {
            throw new IllegalStateException("Could not create in-memory ontology snapshot", exception);
        }
    }

    static OWLOntology create(Collection<OWLDeclarationAxiom> declarations, Collection<OWLSubClassOfAxiom> inclusions) {
        Set<OWLAxiom> axioms = new LinkedHashSet<>(declarations);
        axioms.addAll(inclusions);
        return create(axioms);
    }

    static Set<OWLDeclarationAxiom> declarations(OWLOntology ontology) {
        return ontology.axioms(AxiomType.DECLARATION)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    static Set<OWLSubClassOfAxiom> targetInclusions(OWLOntology ontology) {
        var importedOntology = ontology.importsDeclarations()
                .min(Comparator.comparing(value -> value.getIRI().toString()));
        if (importedOntology.isPresent()) {
            throw new IllegalArgumentException(
                    "Learner targets must be self-contained and may not declare imports; found "
                            + importedOntology.get().getIRI());
        }

        var unsupported = ontology.logicalAxioms()
                .filter(axiom -> !axiom.isOfType(AxiomType.SUBCLASS_OF))
                .min(Comparator.comparing(Object::toString));
        if (unsupported.isPresent()) {
            throw new IllegalArgumentException(
                    "Learner targets admit only SubClassOf logical axioms; found "
                            + unsupported.get().getAxiomType() + ": " + unsupported.get());
        }

        return ontology.axioms(AxiomType.SUBCLASS_OF)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
