package org.possibilisticel.io;

import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.io.FileDocumentSource;
import org.semanticweb.owlapi.model.MissingImportHandlingStrategy;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLOntologyCreationException;
import org.semanticweb.owlapi.model.OWLOntologyLoaderConfiguration;
import org.semanticweb.owlapi.model.OWLOntologyManager;
import org.semanticweb.owlapi.model.parameters.Imports;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.SortedMap;
import java.util.TreeMap;

/** Loads the ontology and fails if any of its imports are missing */
public final class OntologyLoader {
    private OntologyLoader() {
    }

    public static OWLOntology load(Path ontologyPath)
            throws OWLOntologyCreationException {
        Path document = ontologyPath.toAbsolutePath().normalize();
        if (!Files.isRegularFile(document)) {
            throw new IllegalArgumentException("Ontology document does not exist: " + document);
        }

        OWLOntologyManager manager = OWLManager.createOWLOntologyManager();
        OWLOntologyLoaderConfiguration configuration = new OWLOntologyLoaderConfiguration()
                .setMissingImportHandlingStrategy(MissingImportHandlingStrategy.THROW_EXCEPTION);
        return manager.loadOntologyFromOntologyDocument(new FileDocumentSource(document.toFile()), configuration);
    }

    // Keep the same IRI order for query generation, target declarations and learning
    public static SortedMap<String, OWLClass> classesByIri(OWLOntology ontology) {
        var classes = new TreeMap<String, OWLClass>();
        ontology.classesInSignature(Imports.INCLUDED)
                .filter(c -> !c.isOWLThing() && !c.isOWLNothing())
                .forEach(c -> classes.put(c.getIRI().toString(), c));
        return classes;
    }

    public static SortedMap<String, OWLObjectProperty> rolesByIri(OWLOntology ontology) {
        var roles = new TreeMap<String, OWLObjectProperty>();
        ontology.objectPropertiesInSignature(Imports.INCLUDED)
                .filter(r -> !r.isOWLTopObjectProperty() && !r.isOWLBottomObjectProperty())
                .forEach(r -> roles.put(r.getIRI().toString(), r));
        return roles;
    }
}
