package org.possibilisticel.queries;

import org.possibilisticel.cli.Arguments;
import org.possibilisticel.io.ArtifactFiles;
import org.possibilisticel.io.OntologyLoader;
import org.semanticweb.owlapi.model.OWLOntology;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Reads and writes the scoring and reconstruction pools as JSONL */
public final class QueryPool {
    private QueryPool() {
    }

    public static List<QueryRecord> read(Path path) throws IOException {
        List<QueryRecord> records = ArtifactFiles.readJsonLines(path, QueryRecord.class);
        validate(records);
        return records;
    }

    private static void validate(List<QueryRecord> records) {
        Set<String> ids = new HashSet<>();

        for (QueryRecord row : records) {
            row.validate();
            if (!ids.add(row.axiomId())) {
                throw new IllegalArgumentException("Duplicate axiom_id " + row.axiomId());
            }

            QueryRecord first = records.get(0);
            if (!first.dataset().equals(row.dataset()) || first.poolKind() != row.poolKind()) {
                throw new IllegalArgumentException("Query pool mixes datasets or pool kinds");
            }
        }
    }

    public static void export(QueryPoolGenerator.PoolKind poolKind, String[] rawArgs) throws Exception {
        Arguments args = Arguments.parse(rawArgs);
        args.allowOnly("ontology", "output", "name", "overwrite");
        Path ontologyPath = args.requirePath("ontology");
        Path outputPath = args.requirePath("output");
        
        if (Files.exists(outputPath) && !args.overwrite()) {
            throw new IllegalArgumentException("Output already exists; pass --overwrite to replace it: " + outputPath);
        }

        String ontologyName = args.get("name", baseName(ontologyPath));
        OWLOntology ontology = OntologyLoader.load(ontologyPath);
        List<QueryRecord> records = new QueryPoolGenerator(ontology, ontologyName)
                .generate(poolKind);

        ArtifactFiles.writeJsonLines(outputPath, records);
        System.out.println("Wrote " + records.size() + " " + poolKind.jsonName()
                + " records to " + outputPath);
    }

    private static String baseName(Path path) {
        String value = path.getFileName().toString();
        int dot = value.lastIndexOf('.');
        return dot > 0 ? value.substring(0, dot) : value;
    }
}
