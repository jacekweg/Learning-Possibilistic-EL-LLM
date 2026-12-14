package org.possibilisticel.learner;

import org.possibilisticel.cli.Arguments;
import org.possibilisticel.io.ArtifactFiles;
import org.possibilisticel.io.OntologyLoader;
import org.possibilisticel.queries.QueryPool;
import org.possibilisticel.queries.QueryRecord;
import org.possibilisticel.target.ELRhsNormalizer;
import org.possibilisticel.target.ThresholdTargetBuilder;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.formats.RDFXMLDocumentFormat;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Learns a layer at each threshold, then combines the layers */
public final class LayerwiseLearnerCommand {
    private LayerwiseLearnerCommand() {
    }

    public static void run(String[] rawArgs) throws Exception {
        Arguments args = Arguments.parse(rawArgs);
        args.allowOnly("targets-dir", "reconstruction-pool", "output-dir", "seed", "levels", "overwrite");
        Path targetsDirectory = args.requirePath("targets-dir");
        Path reconstructionPoolPath = args.requirePath("reconstruction-pool");
        Path outputDirectory = args.requirePath("output-dir");
        long seed = Long.parseLong(args.get("seed", "42"));
        List<Double> levels = ThresholdTargetBuilder.parseLevels(args.getCsv("levels", "0.75,0.50,0.25"));

        if (ArtifactFiles.directoryHasEntries(outputDirectory) && !args.overwrite()) {
            throw new IllegalArgumentException(
                    "Output directory is not empty; use a new run directory or explicit --overwrite");
        }
        Files.createDirectories(outputDirectory);

        List<QueryRecord> reconstructionPool = QueryPool.read(reconstructionPoolPath);
        var sampler = new ReconstructionQuerySampler(reconstructionPool, OWLManager.getOWLDataFactory(), seed);

        List<LearnedLayer> layers = new ArrayList<>();
        List<Map<String, Object>> reports = new ArrayList<>();
        for (double alpha : levels) {
            String id = layerId(alpha);
            Path targetPath = targetsDirectory.resolve("target_" + id + ".owl");
            OWLOntology target = OntologyLoader.load(targetPath);
            LayerwiseLearner.Result result = new LayerwiseLearner(target, sampler::forTest).learn();
            saveHypothesis(target, result.provisionalAxioms(), outputDirectory.resolve("provisional_" + id + ".owl"));
            layers.add(new LearnedLayer(id, target, result));

            Map<String, Object> report = new LinkedHashMap<>();
            report.put("alpha", alpha);
            report.put("status", result.completed() ? "completed" : "refinement_limit_reached");
            report.put("accepted_refinements", result.acceptedRefinements());
            reports.add(report);
        }

        boolean allCompleted = layers.stream().allMatch(layer -> layer.result().completed());
        // start at the highest threshold and carry each layer over to all lower levels
        if (allCompleted) {
            Set<OWLSubClassOfAxiom> cumulative = Set.of();
            for (LearnedLayer layer : layers) {
                cumulative = ELRhsNormalizer.normalizedUnion(cumulative, layer.result().provisionalAxioms(),
                        layer.target().getOWLOntologyManager().getOWLDataFactory());
                saveHypothesis(layer.target(), cumulative, outputDirectory.resolve("cumulative_" + layer.id() + ".owl"));
            }
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("seed", seed);
        summary.put("samples_per_test", LayerwiseLearner.SAMPLES_PER_TEST);
        summary.put("maximum_accepted_refinements", LayerwiseLearner.MAX_REFINEMENTS);
        summary.put("all_completed", allCompleted);
        summary.put("layers", reports);
        ArtifactFiles.writeJson(outputDirectory.resolve("layerwise_summary.json"), summary);

        if (!allCompleted) {
            throw new IllegalStateException("At least one provisional layer reached the refinement cap");
        }
    }

    private record LearnedLayer(String id, OWLOntology target, LayerwiseLearner.Result result) {
    }

    private static String layerId(double alpha) {
        return "alpha_" + ThresholdTargetBuilder.levelToken(alpha);
    }

    private static void saveHypothesis(
            OWLOntology target,
            Set<OWLSubClassOfAxiom> axioms,
            Path output) throws Exception {
        OWLOntology hypothesis = OntologySnapshots.create(OntologySnapshots.declarations(target), axioms);
        hypothesis.getOWLOntologyManager().saveOntology(hypothesis, new RDFXMLDocumentFormat(), IRI.create(output.toUri()));
    }
}
