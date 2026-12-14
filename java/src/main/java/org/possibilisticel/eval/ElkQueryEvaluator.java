package org.possibilisticel.eval;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.possibilisticel.cli.Arguments;
import org.possibilisticel.io.ArtifactFiles;
import org.possibilisticel.io.OntologyLoader;
import org.possibilisticel.queries.QueryPool;
import org.possibilisticel.queries.QueryRecord;
import org.semanticweb.elk.owlapi.ElkReasonerConfiguration;
import org.semanticweb.elk.owlapi.ElkReasonerFactory;
import org.semanticweb.elk.reasoner.config.ReasonerConfiguration;
import org.semanticweb.owlapi.reasoner.InferenceType;
import org.semanticweb.owlapi.reasoner.NullReasonerProgressMonitor;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Runs queries on saved ontologies with ELK to double-check the pool evaluator */
public final class ElkQueryEvaluator {
    private ElkQueryEvaluator() {
    }

    public static void run(String[] rawArgs) throws Exception {
        Arguments args = Arguments.parse(rawArgs);
        args.allowOnly("target", "provisional", "cumulative", "pool", "output-dir");
        Path output = args.requirePath("output-dir");
        if (ArtifactFiles.directoryHasEntries(output)) {
            throw new IllegalArgumentException("Evaluation output directory is not empty: " + output);
        }

        List<QueryRecord> pool = QueryPool.read(args.requirePath("pool"));
        boolean[] targetAnswers = answerQueries(args.requirePath("target"), pool);
        boolean[] provisionalAnswers = answerQueries(args.requirePath("provisional"), pool);
        boolean[] cumulativeAnswers = answerQueries(args.requirePath("cumulative"), pool);

        List<ObjectNode> rows = new ArrayList<>(pool.size());
        for (int index = 0; index < pool.size(); index++) {
            ObjectNode row = ArtifactFiles.JSON.createObjectNode();
            row.put("axiom_id", pool.get(index).axiomId());
            row.put("target_entailed", targetAnswers[index]);

            ObjectNode hypotheses = row.putObject("hypothesis_entailments");
            hypotheses.put("provisional", provisionalAnswers[index]);
            hypotheses.put("cumulative", cumulativeAnswers[index]);

            rows.add(row);
        }
        ArtifactFiles.writeJsonLines(output.resolve("entailments.jsonl"), rows);
    }

    private static boolean[] answerQueries(Path path, List<QueryRecord> pool) throws Exception {
        var ontology = OntologyLoader.load(path);
        var dataFactory = ontology.getOWLOntologyManager().getOWLDataFactory();
        var settings = new ElkReasonerConfiguration(new NullReasonerProgressMonitor());

        settings.getElkConfiguration().setParameter(ReasonerConfiguration.NUM_OF_WORKING_THREADS, "1");
        var reasoner = new ElkReasonerFactory().createReasoner(ontology, settings);

        try {
            reasoner.precomputeInferences(InferenceType.CLASS_HIERARCHY);
            boolean[] answers = new boolean[pool.size()];
            for (int index = 0; index < pool.size(); index++) {
                answers[index] = reasoner.isEntailed(pool.get(index).toAxiom(dataFactory));
            }
            return answers;
        } finally {
            reasoner.dispose();
        }
    }
}
