package org.possibilisticel.cli;

import org.possibilisticel.eval.ElkQueryEvaluator;
import org.possibilisticel.learner.LayerwiseLearnerCommand;
import org.possibilisticel.queries.QueryPoolGenerator.PoolKind;
import org.possibilisticel.queries.QueryPool;
import org.possibilisticel.reference.HermitReferenceLabeler;
import org.possibilisticel.reference.SourceDeclarationRepairer;
import org.possibilisticel.target.ThresholdTargetBuilder;

import java.util.Arrays;

public final class Main {
    private Main() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || "--help".equals(args[0]) || "help".equals(args[0])) {
            printHelp();
            return;
        }
        String[] rest = Arrays.copyOfRange(args, 1, args.length);
        switch (args[0]) {
            case "export-scored-pool" -> QueryPool.export(PoolKind.SCORED, rest);
            case "export-reconstruction-pool" -> QueryPool.export(PoolKind.RECONSTRUCTION, rest);
            case "label-reference" -> HermitReferenceLabeler.run(rest);
            case "repair-source-declarations" -> SourceDeclarationRepairer.run(rest);
            case "build-targets" -> ThresholdTargetBuilder.run(rest);
            case "learn-layerwise" -> LayerwiseLearnerCommand.run(rest);
            case "evaluate-exhaustive" -> ElkQueryEvaluator.run(rest);
            default -> {
                System.err.println("Unknown command: " + args[0]);
                printHelp();
                System.exit(2);
            }
        }
    }

    private static void printHelp() {
        System.out.println("""
                Possibilistic EL experiments

                Commands:
                  export-scored-pool          Generate the inclusions scored by the model.
                  export-reconstruction-pool  Generate the queries used for learning and evaluation.
                  label-reference             Use HermiT to label the scored pool against the original ontology.
                  repair-source-declarations  Add only missing declarations for entities already used in source axioms.
                  build-targets               Apply the possibility transform and build normalized cuts.
                  learn-layerwise             Learn provisional and cumulative hypotheses on fresh samples.
                  evaluate-exhaustive         Cross-check ELK answers for target, provisional and cumulative ontologies.

                Run a command without its required options to see a concise error.
                See the repository README for complete examples.
                """);
    }
}
