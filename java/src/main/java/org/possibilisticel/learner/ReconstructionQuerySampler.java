package org.possibilisticel.learner;

import org.possibilisticel.io.ArtifactFiles;
import org.possibilisticel.queries.QueryPoolGenerator.PoolKind;
import org.possibilisticel.queries.QueryRecord;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Supplier;

/** Samples uniformly among nonempty families, then uniformly among queries in that family */
public final class ReconstructionQuerySampler {
    private final List<List<OWLSubClassOfAxiom>> families;
    private final long learnerSeed;

    public ReconstructionQuerySampler(
            List<QueryRecord> reconstructionPool,
            OWLDataFactory dataFactory, long learnerSeed) {
        this.learnerSeed = learnerSeed;
        if (reconstructionPool.isEmpty() || reconstructionPool.get(0).poolKind() != PoolKind.RECONSTRUCTION) {
            throw new IllegalArgumentException("Learning requires a nonempty reconstruction pool");
        }

        Map<String, List<OWLSubClassOfAxiom>> byFamily = new LinkedHashMap<>();
        // sort first so reordering the file won't change which queries we draw
        for (QueryRecord record : reconstructionPool.stream()
                .sorted(Comparator.comparing(QueryRecord::family)
                        .thenComparing(QueryRecord::axiomId)).toList()) {
            byFamily.computeIfAbsent(record.family(), ignored -> new ArrayList<>()).add(record.toAxiom(dataFactory));
        }
        this.families = List.copyOf(byFamily.values());
    }

    public Supplier<OWLSubClassOfAxiom> forTest(int testIndex) {
        var random = new SplittableRandom(batchSeed(learnerSeed, testIndex));
        return () -> {
            List<OWLSubClassOfAxiom> family = families.get(random.nextInt(families.size()));
            return family.get(random.nextInt(family.size()));
        };
    }

    /** The learner seed and test number determine which queries we sample,
     * regardless of the certainty level or how early previous tests stopped */
    static long batchSeed(long learnerSeed, int testIndex) {
        if (testIndex < 0) {
            throw new IllegalArgumentException("testIndex must be non-negative");
        }
        byte[] key = (learnerSeed + ":" + testIndex).getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.wrap(ArtifactFiles.sha256Digest().digest(key)).getLong();
    }
}
