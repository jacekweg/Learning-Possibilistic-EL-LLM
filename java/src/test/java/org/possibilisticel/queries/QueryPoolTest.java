package org.possibilisticel.queries;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.possibilisticel.io.OntologyLoader;
import org.possibilisticel.learner.ReconstructionQuerySampler;
import org.possibilisticel.queries.QueryPoolGenerator.PoolKind;
import org.possibilisticel.reference.SourceDeclarationRepairer;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.AxiomType;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.profiles.OWL2DLProfile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueryPoolTest {
    @TempDir Path dir;
    private Path source;
    private OWLOntology ontology;
    private QueryPoolGenerator generator;

    @BeforeEach
    void loadExample() throws Exception {
        source = dir.resolve("source.owl");
        Files.writeString(source, """
                Ontology(<urn:test:source>
                    SubClassOf(<urn:test#A> <urn:test#B>)
                    SubClassOf(<urn:test#B> ObjectSomeValuesFrom(<urn:test#r> <urn:test#C>))
                )
                """);
        ontology = OntologyLoader.load(source);
        generator = new QueryPoolGenerator(ontology, "example");
    }

    @Test
    void poolsContainExactlyTheAllowedQueries() {
        var scored = generator.generate(PoolKind.SCORED);
        var reconstruction = generator.generate(PoolKind.RECONSTRUCTION);
        assertEquals(Map.of("atomic", 6L, "existential_right", 9L, "conjunction_right", 3L), counts(scored));
        assertEquals(Map.of("atomic", 6L, "existential_right", 9L, "conjunction_left", 3L,
                "existential_left", 9L), counts(reconstruction));

        for (var pool : List.of(scored, reconstruction)) {
            assertEquals(pool.size(), pool.stream().map(QueryRecord::axiomId).distinct().count());
            for (var query : pool) {
                query.validate();
                if (query.family().startsWith("existential")) continue;
                assertTrue(Collections.disjoint(query.lhsClassIris(), query.rhsClassIris()));
                for (var side : List.of(query.lhsClassIris(), query.rhsClassIris())) {
                    assertEquals(side.stream().distinct().sorted().toList(), side);
                }
            }
        }
    }

    private static Map<String, Long> counts(List<QueryRecord> queries) {
        return queries.stream().collect(Collectors.groupingBy(QueryRecord::family, Collectors.counting()));
    }

    @Test
    void seededSamplingGivesEqualWeightToFamiliesOfDifferentSizes() {
        var pool = generator.generate(PoolKind.RECONSTRUCTION);
        var factory = OWLManager.getOWLDataFactory();
        var families = pool.stream().collect(Collectors.toMap(q -> q.toAxiom(factory), QueryRecord::family));
        var sampler = new ReconstructionQuerySampler(pool, factory, 42);
        var draws = Stream.generate(sampler.forTest(0)).limit(4096).toList();

        var frequencies = draws.stream().collect(Collectors.groupingBy(families::get, Collectors.counting()));
        assertEquals(4, frequencies.size());
        frequencies.forEach((family, count) -> assertEquals(1024, count.doubleValue(), 100, family));
        assertEquals(pool.size(), draws.stream().distinct().count());

        var replay = new ReconstructionQuerySampler(pool, factory, 42);
        var otherSeed = new ReconstructionQuerySampler(pool, factory, 43);
        assertEquals(draws, Stream.generate(replay.forTest(0)).limit(draws.size()).toList());
        assertNotEquals(draws, Stream.generate(sampler.forTest(1)).limit(draws.size()).toList());
        assertNotEquals(draws, Stream.generate(otherSeed.forTest(0)).limit(draws.size()).toList());
    }

    @Test
    void addingDeclarationsPreservesTheLogicalAxioms() throws Exception {
        var profile = new OWL2DLProfile();
        assertFalse(profile.checkOntology(ontology).isInProfile());
        Path output = dir.resolve("repaired.owl");
        SourceDeclarationRepairer.run(new String[]{"--ontology", source.toString(),
                "--output-ontology", output.toString(), "--output-ledger", dir.resolve("repair.json").toString()});

        var repaired = OntologyLoader.load(output);
        assertTrue(profile.checkOntology(repaired).isInProfile());
        assertEquals(4, repaired.getAxiomCount(AxiomType.DECLARATION));
        assertEquals(ontology.getLogicalAxioms(), repaired.getLogicalAxioms());
    }
}
