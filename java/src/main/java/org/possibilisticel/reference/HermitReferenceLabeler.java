package org.possibilisticel.reference;

import org.possibilisticel.cli.Arguments;
import org.possibilisticel.io.ArtifactFiles;
import org.possibilisticel.io.OntologyLoader;
import org.possibilisticel.queries.QueryPool;
import org.possibilisticel.queries.QueryPoolGenerator.PoolKind;
import org.possibilisticel.queries.QueryRecord;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.profiles.OWL2DLProfile;
import org.semanticweb.owlapi.reasoner.InferenceType;
import org.semanticweb.owlapi.reasoner.OWLReasoner;
import org.semanticweb.owlapi.reasoner.OWLReasonerFactory;
import org.semanticweb.owlapi.reasoner.SimpleConfiguration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/** Saves the IDs of scored inclusions that follow from the original ontology */
public final class HermitReferenceLabeler {
    private static final String HERMIT_FACTORY = "org.semanticweb.HermiT.ReasonerFactory";
    static final long DEFAULT_TIMEOUT_MILLIS = 300_000L;

    private HermitReferenceLabeler() {
    }

    public static void run(String[] rawArgs) throws Exception {
        Arguments args = Arguments.parse(rawArgs);
        args.allowOnly("ontology", "output-dir", "timeout-ms", "scored-pool", "reconstruction-pool", "overwrite");
        Path ontologyPath = args.requirePath("ontology");
        Path output = args.requirePath("output-dir");
        Path scored = args.requirePath("scored-pool");
        Path reconstruction = args.requirePath("reconstruction-pool");
        long timeoutMillis = parsePositiveTimeoutMillis(args.get("timeout-ms", Long.toString(DEFAULT_TIMEOUT_MILLIS)));

        if (ArtifactFiles.directoryHasEntries(output) && !args.overwrite()) {
            throw new IllegalArgumentException("Reference output directory is not empty: " + output);
        }
        Files.createDirectories(output);
        Path manifest = output.resolve("metadata.json");
        // clear the old manifest so a failed rerun won't look complete
        if (args.overwrite()) {
            Files.deleteIfExists(manifest);
        }

        OWLOntology ontology = OntologyLoader.load(ontologyPath);
        var profile = new OWL2DLProfile().checkOntology(ontology);
        if (!profile.isInProfile()) {
            throw new IllegalStateException("Reference ontology is outside OWL 2 DL: " + profile.getViolations());
        }

        var scoredPool = readPool(scored, PoolKind.SCORED);
        var reconstructionPool = readPool(reconstruction, PoolKind.RECONSTRUCTION);
        String dataset = scoredPool.get(0).dataset();
        if (!dataset.equals(reconstructionPool.get(0).dataset())) {
            throw new IllegalArgumentException("Scored and reconstruction pools must share a dataset");
        }

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("dataset", dataset);
        metadata.put("admitted_sha256", ArtifactFiles.sha256(ontologyPath));
        metadata.put("reasoner", "HermiT 1.4.5.519");
        // reconstruction uses the target's answers, so only the pool size and hash matter here
        metadata.put("reconstruction", Map.of("rows", reconstructionPool.size(),
                                              "pool_sha256", ArtifactFiles.sha256(reconstruction)));

        // only this command needs HermiT, so we keep it separate from the ELK application JAR
        var factory = Class.forName(HERMIT_FACTORY).asSubclass(OWLReasonerFactory.class)
                .getDeclaredConstructor().newInstance();
        OWLReasoner reasoner = factory.createReasoner(ontology, new SimpleConfiguration(timeoutMillis));
        try {
            if (!reasoner.isConsistent()) {
                throw new IllegalStateException("Reference ontology is inconsistent: " + ontologyPath);
            }
            reasoner.precomputeInferences(InferenceType.CLASS_HIERARCHY);
            OWLDataFactory dataFactory = ontology.getOWLOntologyManager().getOWLDataFactory();
            Path labels = output.resolve("scored-positive-ids.txt.gz");
            metadata.put("scored", labelPool(dataFactory, reasoner, scoredPool, scored, labels));
        } finally {
            reasoner.dispose();
        }
        ArtifactFiles.writeJson(manifest, metadata);
    }

    private static List<QueryRecord> readPool(Path path, PoolKind kind) throws IOException {
        List<QueryRecord> pool = QueryPool.read(path);
        if (pool.isEmpty() || pool.get(0).poolKind() != kind) {
            throw new IllegalArgumentException("Expected a nonempty " + kind.jsonName() + " pool: " + path);
        }
        return pool;
    }

    private static Map<String, Object> labelPool(OWLDataFactory factory, OWLReasoner reasoner,
                                                 List<QueryRecord> pool, Path path, Path labels) throws IOException {
        StringBuilder positives = new StringBuilder();
        int count = 0;
        for (QueryRecord record : pool) {
            if (reasoner.isEntailed(record.toAxiom(factory))) {
                positives.append(record.axiomId()).append('\n');
                count++;
            }
        }

        String ids = positives.toString();
        try (var gzip = new GZIPOutputStream(Files.newOutputStream(labels))) {
            gzip.write(ids.getBytes(StandardCharsets.US_ASCII));
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("rows", pool.size());
        summary.put("entailed", count);
        summary.put("pool_sha256", ArtifactFiles.sha256(path));
        summary.put("positive_ids_sha256", ArtifactFiles.sha256(ids));
        return summary;
    }

    static long parsePositiveTimeoutMillis(String raw) {
        long value = Long.parseLong(raw);
        if (value <= 0) {
            throw new IllegalArgumentException("--timeout-ms must be positive: " + raw);
        }
        return value;
    }
}
