import argparse
import json
import subprocess
import sys
import tempfile
from pathlib import Path

from experiment import ELK_PAIRS, EXPERIMENTS, LAYER_FILES, ROOT, SEEDS, STAGES

sys.path.insert(0, str(ROOT / "python/src"))
from possibilistic_el.closure import closure_from_owl, family_sizes, pool_queries
from possibilistic_el.io import read_jsonl, require, write_csv
from possibilistic_el.reconstruction import (grade_recovery, grade_summary, layer_disagreement,
                                             positive_recall_inputs, role_grade_groups, role_queries)
from possibilistic_el.reference_agreement import read_reference, read_scores, reference_rows


def elk_comparison(args, seed, alpha, paths, ontologies):
    target_path, provisional_path, cumulative_path = paths
    checked = []
    with tempfile.TemporaryDirectory() as work:
        for pool in ("reconstruction", "scored"):
            output = Path(work) / pool
            subprocess.run(["java", "-jar", args.jar, "evaluate-exhaustive",
                            "--target", target_path, "--provisional", provisional_path, "--cumulative", cumulative_path,
                            "--pool", args.pools / pool / (args.dataset + ".jsonl"),
                            "--output-dir", output], check=True)

            expected = {axiom_id: tuple(ontology.entails(*query) for ontology in ontologies)
                        for axiom_id, query in pool_queries(ontologies[0], pool)}
            observed = {}

            for row in read_jsonl(output / "entailments.jsonl"):
                axiom_id = row["axiom_id"]
                require(axiom_id not in observed, f"Duplicate ELK answer for {axiom_id}")
                learned = row["hypothesis_entailments"]
                observed[axiom_id] = (row["target_entailed"], learned["provisional"], learned["cumulative"])

            require(observed == expected, f"ELK disagrees on {args.dataset}/{pool}")
            checked.append(dict(dataset=args.dataset, model=args.model, seed=seed, alpha=alpha,
                                pool=pool, rows=len(observed)))
    return checked


def evaluate_model_dataset(args):
    run, model, dataset = args.run_dir, args.model, args.dataset
    pair = Path(model, dataset)
    target_dir = run / "targets" / pair
    metrics_dir = run / "metrics" / pair

    target_paths = {level: target_dir / ("target_" + name) for level, name in LAYER_FILES.items()}
    targets = {level: closure_from_owl(path.read_bytes()) for level, path in target_paths.items()}
    signature = targets[max(targets)]

    for target in targets.values():
        require(signature.classes == target.classes and signature.roles == target.roles,
                "Target signatures differ by threshold")

    sizes = family_sizes(signature)
    scored_queries = dict(pool_queries(signature, "scored"))
    metadata, reference_ids = read_reference(EXPERIMENTS / "labels" / dataset)
    require(sum(sizes.values()) == metadata["reconstruction"]["rows"], "Incomplete reconstruction pool")

    probabilities, score_digest = read_scores(run / "scores" / pair / "scores.jsonl")
    reference = list(reference_rows(run, model, dataset, queries=scored_queries, targets=targets,
                                    score_data=(probabilities, score_digest), reference=(metadata, reference_ids)))
    
    grade_groups = role_grade_groups(targets, role_queries(scored_queries.items()), probabilities)
    positive_role_masks = targets[min(targets)].family_masks["existential_right"]

    layers, grades = [], []
    for seed in map(int, SEEDS):
        hypothesis_dir = run / "hypotheses" / pair / f"seed_{seed}"
        summary = json.loads((hypothesis_dir / "layerwise_summary.json").read_bytes())
        layer_reports = {layer["alpha"]: layer for layer in summary["layers"]}
        require(summary["seed"] == seed and summary["all_completed"] and layer_reports.keys() == targets.keys(),
                f"Incomplete learner at {model}/{dataset}/{seed}")

        cumulative_errors = []
        cumulative_layers = {}
        for alpha, filename in LAYER_FILES.items():
            target = targets[alpha]
            report = layer_reports[alpha]
            paths, ontologies = [target_paths[alpha]], [target]

            row = dict(model=model, dataset=dataset, seed=seed, alpha=alpha,
                       level_status=report["status"], refinements=report["accepted_refinements"],
                       reconstruction_rows=sum(sizes.values()), nonempty_families=sum(size > 0 for size in sizes.values()),
                       existential_right_rows=sizes["existential_right"])

            for stage in STAGES:
                path = hypothesis_dir / (stage + "_" + filename)
                hypothesis = closure_from_owl(path.read_bytes())
                stage_metrics, errors = layer_disagreement(target, hypothesis, sizes, stage)

                row.update(stage_metrics)
                paths.append(path)
                ontologies.append(hypothesis)
                
                if stage == "cumulative":
                    cumulative_errors.append(errors)
                    cumulative_layers[alpha] = hypothesis
                    row.update(positive_recall_inputs(target, hypothesis, sizes))

            # use ELK to double-check one small ontology and one GALEN module
            if (model, dataset) in ELK_PAIRS and seed == 42 and alpha == 0.5:
                checked = elk_comparison(args, seed, alpha, paths, ontologies)
                write_csv(metrics_dir / "elk-comparison.csv", checked)
            layers.append(row)

        grade_row = grade_summary(model, dataset, seed, cumulative_errors, sizes, positive_role_masks)
        grade_row.update(grade_recovery(cumulative_layers, grade_groups))
        grades.append(grade_row)

    for name, data in [("reference", reference), ("layers", layers), ("grades", grades)]:
        write_csv(metrics_dir / (name + ".csv"), data)
    print(f"Evaluated {model}/{dataset} on {sum(sizes.values())} reconstruction queries at each threshold and seed.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    
    for name in ("model", "dataset"):
        parser.add_argument("--" + name, required=True)

    for name in ("run-dir", "jar", "pools"):
        parser.add_argument("--" + name, type=Path, required=True)
    
    evaluate_model_dataset(parser.parse_args())
