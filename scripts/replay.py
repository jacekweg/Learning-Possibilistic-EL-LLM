import argparse
import csv
import io
import json
import os
import subprocess
import sys
from pathlib import Path
from zipfile import ZipFile

from experiment import DATASETS, EXPERIMENTS, LARGE_DATASET_QUERY_COUNT, MODELS, ROOT, read_manifest
from generate_pools import generate_query_pools


def restore_model_scores(archive, run, dataset, model):
    path = run / "scores" / model / dataset / "scores.jsonl"
    path.parent.mkdir(parents=True)
    identity = dict(score_schema_version=2, run_kind="final",
                    cache_fingerprint=f"published/{model}/{dataset}")
    
    with archive.open(f"{dataset}.csv") as member, path.open("x") as out:
        for row in csv.DictReader(io.TextIOWrapper(member, encoding="utf-8")):
            p_yes = float(row[model])
            record = dict(identity, axiom_id=row["axiom_id"], p_yes=p_yes, p_no=1 - p_yes)
            out.write(json.dumps(record) + "\n")


def main():
    datasets = read_manifest(DATASETS)
    models = [row["model_key"] for row in read_manifest(MODELS)]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", choices=models, help="replay one model (default: all)")
    parser.add_argument("--dataset", choices=[d["dataset"] for d in datasets],
                        help="replay one ontology (default: all)")
    parser.add_argument("--run-dir", type=Path, default=ROOT / "runs/replay",
                        help="fresh directory for replay inputs, OWLs and measurements")
    parser.add_argument("--jar", type=Path, default=ROOT / "java/target/possibilistic-el-all.jar",
                        help="executable JAR built by make package")
    args = parser.parse_args()

    jar = args.jar.resolve(strict=True)
    run = args.run_dir.resolve()
    run.mkdir(parents=True)
    pools = run / "pools"
    selected_models = [args.model] if args.model else models

    with ZipFile(EXPERIMENTS / "results/scores.zip") as archive:
        for row in datasets:
            dataset = row["dataset"]
            if args.dataset and dataset != args.dataset:
                continue

            generate_query_pools(dataset, pools, jar)
            large = int(row["expected_scored_count"]) >= LARGE_DATASET_QUERY_COUNT
            for model in selected_models:
                restore_model_scores(archive, run, dataset, model)
                env = dict(os.environ, PROJECT_DIR=str(ROOT), RUN_DIR=str(run), POOLS=str(pools),
                           JAR_PATH=str(jar), PYTHON_BIN=sys.executable, DATASET=dataset, MODEL_KEY=model,
                           HEAP="24g" if large else "4g")
                subprocess.run(["bash", ROOT / "slurm/learn.sh", "--local"], env=env, check=True)

    # the tables need results from every model and dataset
    if not args.model and not args.dataset:
        subprocess.run([sys.executable, ROOT / "scripts/reproduce.py", "--run-dir", run], check=True)


if __name__ == "__main__":
    main()
