package org.possibilisticel.reference;

import org.possibilisticel.cli.Arguments;
import org.possibilisticel.io.ArtifactFiles;
import org.possibilisticel.io.OntologyLoader;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.model.OWLLogicalAxiom;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLOntologyManager;
import org.semanticweb.owlapi.profiles.OWL2DLProfile;
import org.semanticweb.owlapi.profiles.OWLProfileViolation;
import org.semanticweb.owlapi.profiles.violations.UndeclaredEntityViolation;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Adds the declarations that the OWL 2 DL check reports as missing.
 * For example, a name used as a class gets a class declaration.
 */
public final class SourceDeclarationRepairer {
    private SourceDeclarationRepairer() {
    }

    public static void run(String[] rawArgs) throws Exception {
        Arguments args = Arguments.parse(rawArgs);
        args.allowOnly("ontology", "output-ontology", "output-ledger", "overwrite");
        Path sourcePath = args.requirePath("ontology").toAbsolutePath().normalize();
        Path outputPath = args.requirePath("output-ontology").toAbsolutePath().normalize();
        Path ledgerPath = args.requirePath("output-ledger").toAbsolutePath().normalize();

        if ((Files.exists(outputPath) || Files.exists(ledgerPath)) && !args.overwrite()) {
            throw new IllegalArgumentException(
                    "Repair output already exists; choose new paths or pass --overwrite");
        }
        Set<File> paths = new HashSet<>();
        for (Path path : List.of(sourcePath, outputPath, ledgerPath)) {
            if (!paths.add(path.toFile().getCanonicalFile())) {
                throw new IllegalArgumentException("Source, repaired ontology and ledger must have distinct paths");
            }
        }

        OWLOntology ontology = OntologyLoader.load(sourcePath);
        OWLOntologyManager manager = ontology.getOWLOntologyManager();
        List<OWLProfileViolation> violations = new OWL2DLProfile().checkOntology(ontology).getViolations();
        if (violations.isEmpty()) {
            throw new IllegalArgumentException(
                    "Source ontology is already in OWL 2 DL; no declaration repair is needed");
        }

        Set<OWLEntity> undeclaredEntities = new TreeSet<>();
        for (OWLProfileViolation violation : violations) {
            if (!(violation instanceof UndeclaredEntityViolation undeclared)) {
                throw new IllegalArgumentException(
                        "Declaration repair refused non-declaration profile violation: " + violation);
            }

            OWLEntity entity = undeclared.getEntity();
            OWLAxiom sourceAxiom = violation.getAxiom();
            if (entity == null || entity.isBuiltIn() || sourceAxiom == null
                    || sourceAxiom.signature().noneMatch(entity::equals)) {
                throw new IllegalArgumentException(
                        "Expected a user-defined name occurring in the source axiom: "
                                + violation);
            }
            if (!undeclared.getOntology().equals(ontology)) {
                throw new IllegalArgumentException(
                        "Declaration repair cannot modify an imported ontology: " + violation);
            }
            undeclaredEntities.add(entity);
        }

        Set<OWLLogicalAxiom> originalLogicalAxioms = Set.copyOf(ontology.getLogicalAxioms());
        List<Map<String, String>> declarations = new ArrayList<>();
        for (OWLEntity entity : undeclaredEntities) {
            manager.addAxiom(ontology, manager.getOWLDataFactory().getOWLDeclarationAxiom(entity));
            Map<String, String> row = new LinkedHashMap<>();
            row.put("entity_iri", entity.getIRI().toString());
            row.put("entity_type", entity.getEntityType().getName());
            declarations.add(row);
        }

        if (!originalLogicalAxioms.equals(ontology.getLogicalAxioms())) {
            throw new IllegalStateException("Adding declarations changed the logical axioms");
        }
        var repairedReport = new OWL2DLProfile().checkOntology(ontology);
        if (!repairedReport.isInProfile()) {
            throw new IllegalStateException(
                    "Declaration-only repair left OWL 2 DL violations: "
                            + repairedReport.getViolations());
        }

        Files.createDirectories(outputPath.getParent());
        Path temporary = outputPath.resolveSibling("repair-" + UUID.randomUUID() + ".owl");
        try {
            manager.saveOntology(ontology, IRI.create(temporary.toUri()));
            if (args.overwrite() && Files.isRegularFile(ledgerPath)) {
                Files.deleteIfExists(ledgerPath);
            }
            ArtifactFiles.replaceAtomically(temporary, outputPath);
        } finally {
            Files.deleteIfExists(temporary);
        }

        Map<String, Object> ledger = new LinkedHashMap<>();
        ledger.put("declarations_added", declarations.size());
        ledger.put("declarations", declarations);
        ledger.put("logical_axioms_preserved", originalLogicalAxioms.size());
        ArtifactFiles.writeJson(ledgerPath, ledger);
        System.out.println("Added " + declarations.size() + " declarations to " + outputPath);
    }
}

