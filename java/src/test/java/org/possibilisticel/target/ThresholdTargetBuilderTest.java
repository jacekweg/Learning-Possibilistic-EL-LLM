package org.possibilisticel.target;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.possibilisticel.io.ArtifactFiles;
import org.possibilisticel.io.OntologyLoader;
import org.possibilisticel.queries.QueryPoolGenerator;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.AxiomType;
import org.semanticweb.owlapi.model.IRI;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.possibilisticel.target.PossibilityTransform.necessity;

class ThresholdTargetBuilderTest {
    @Test
    void necessityMatchesTheThreeThresholdsAndOtherExponents() {
        assertEquals(0, necessity(0.5, 1));
        assertEquals(0.25, necessity(0.625, 1));
        assertEquals(0.50, necessity(0.750, 1));
        assertEquals(0.75, necessity(0.875, 1));
        assertEquals(1, necessity(1, 1));
        assertEquals(2.0 / 3, necessity(0.75, 2), 1e-15);
        assertEquals(0.75 * Math.log(3) * 1e-20, necessity(0.75, 1e-20), 1e-35);
    }

    @Test
    void targetsUseScoresByIdAndRetainTheFullVocabulary(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("source.owl");
        Files.writeString(source, """
                Ontology(<urn:test:source>
                    Declaration(Class(<urn:test#A>)) Declaration(Class(<urn:test#B>))
                    Declaration(Class(<urn:test#C>)) Declaration(ObjectProperty(<urn:test#r>))
                )
                """);
        var pool = new QueryPoolGenerator(OntologyLoader.load(source), "example")
                .generate(QueryPoolGenerator.PoolKind.SCORED);
        var factory = OWLManager.getOWLDataFactory();
        var a = factory.getOWLClass(IRI.create("urn:test#A"));
        var b = factory.getOWLClass(IRI.create("urn:test#B"));
        var c = factory.getOWLClass(IRI.create("urn:test#C"));
        var ab = factory.getOWLSubClassOfAxiom(a, b);
        var bc = factory.getOWLSubClassOfAxiom(b, c);
        var ca = factory.getOWLSubClassOfAxiom(c, a);
        var probabilities = Map.of(ab, 0.875, bc, 0.75, ca, 0.625);

        var scores = new ArrayList<ObjectNode>();
        for (var query : pool) {
            double yes = probabilities.getOrDefault(query.toAxiom(factory), 0.0);
            scores.add(ArtifactFiles.JSON.createObjectNode()
                    .put("axiom_id", query.axiomId()).put("p_yes", yes).put("p_no", 1 - yes)
                    .put("score_schema_version", 2).put("run_kind", "final").put("cache_fingerprint", "test"));
        }

        // scores must match by id even when their order differs from the pool
        Collections.reverse(scores);
        Path queries = dir.resolve("pool.jsonl");
        Path input = dir.resolve("scores.jsonl");
        Path output = dir.resolve("targets");
        ArtifactFiles.writeJsonLines(queries, pool);
        ArtifactFiles.writeJsonLines(input, scores);
        String[] args = {"--ontology", source.toString(), "--scored-pool", queries.toString(),
                "--scores", input.toString(), "--output-dir", output.toString(), "--overwrite"};
        ThresholdTargetBuilder.run(args);

        var high = OntologyLoader.load(output.resolve("target_alpha_0p75.owl"));
        var middle = OntologyLoader.load(output.resolve("target_alpha_0p5.owl"));
        var low = OntologyLoader.load(output.resolve("target_alpha_0p25.owl"));
        assertEquals(4, high.getAxiomCount(AxiomType.DECLARATION));
        assertEquals(Set.of(ab), high.getLogicalAxioms());
        assertEquals(Set.of(ab, bc), middle.getLogicalAxioms());
        assertEquals(Set.of(ab, bc, ca), low.getLogicalAxioms());

        scores.get(0).put("axiom_id", "unknown");
        ArtifactFiles.writeJsonLines(input, scores);
        assertThrows(IllegalArgumentException.class, () -> ThresholdTargetBuilder.run(args));
    }
}
