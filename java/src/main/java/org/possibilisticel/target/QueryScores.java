package org.possibilisticel.target;

import com.fasterxml.jackson.databind.JsonNode;
import org.possibilisticel.io.ArtifactFiles;
import org.possibilisticel.queries.QueryRecord;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Stores one model's Yes probabilities for a dataset, indexed by axiom ID */
record QueryScores(Map<String, Double> yesProbabilityById) {
    static final int SCORE_SCHEMA_VERSION = 2;

    QueryScores {
        yesProbabilityById = Map.copyOf(yesProbabilityById);
    }

    static QueryScores read(Path path) throws IOException {
        Map<String, Double> probabilities = new LinkedHashMap<>();
        int rowNumber = 0;
        String cacheFingerprint = null;
        for (JsonNode node : ArtifactFiles.readJsonLines(path, JsonNode.class)) {
            rowNumber++;
            String axiomId = requireText(node, "axiom_id", rowNumber);
            double probabilityYes = readYesProbability(node, axiomId, rowNumber);
            String rowFingerprint = requireText(node, "cache_fingerprint", rowNumber);

            if (!"final".equals(node.path("run_kind").asText()) || node.has("score_source_kind")
                    || node.has("synthetic_exact_teacher") || node.has("synthetic_demo")) {
                throw new IllegalArgumentException("Expected a final model score at row " + rowNumber);
            }
            if (cacheFingerprint != null && !cacheFingerprint.equals(rowFingerprint)) {
                throw new IllegalArgumentException("Score file mixes cache fingerprints at row " + rowNumber);
            }
            cacheFingerprint = rowFingerprint;
            if (probabilities.put(axiomId, probabilityYes) != null) {
                throw new IllegalArgumentException("Duplicate axiom_id in score file: " + axiomId);
            }
        }

        if (rowNumber == 0) {
            throw new IllegalArgumentException("Score file is empty: " + path);
        }
        return new QueryScores(probabilities);
    }

    private static double readYesProbability(JsonNode row, String axiomId, int rowNumber) {
        JsonNode version = row.get("score_schema_version");
        if (version == null || !version.isIntegralNumber() || version.intValue() != SCORE_SCHEMA_VERSION) {
            throw new IllegalArgumentException("Score row " + rowNumber
                    + " must have score_schema_version=" + SCORE_SCHEMA_VERSION);
        }

        if (!row.path("p_yes").isNumber() || !row.path("p_no").isNumber()) {
            throw new IllegalArgumentException("Score row " + rowNumber + " needs numeric p_yes and p_no");
        }
        double yes = row.get("p_yes").doubleValue();
        double no = row.get("p_no").doubleValue();
        if (!isProbability(yes) || !isProbability(no) || Math.abs(yes + no - 1.0) > 1e-9) {
            throw new IllegalArgumentException(
                    "p_yes and p_no must be finite, in [0,1], and sum to one for " + axiomId);
        }
        return yes;
    }

    private static boolean isProbability(double value) {
        return Double.isFinite(value) && value >= 0.0 && value <= 1.0;
    }

    void requireMatchingIds(List<QueryRecord> queries) {
        // Both readers already reject duplicate IDs
        if (queries.size() != yesProbabilityById.size()
                || queries.stream().anyMatch(query -> !yesProbabilityById.containsKey(query.axiomId()))) {
            throw new IllegalArgumentException("The score file and query pool contain different axiom IDs");
        }
    }

    private static String requireText(JsonNode node, String field, int rowNumber) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException(
                    "Score row " + rowNumber + " requires nonempty textual " + field);
        }
        return value.asText();
    }
}
