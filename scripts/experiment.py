import argparse
import csv
import os
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
EXPERIMENTS = ROOT / "experiments"
MODELS = EXPERIMENTS / "models.tsv"
DATASETS = EXPERIMENTS / "datasets.tsv"
PROMPT_DIR = EXPERIMENTS / "prompts"
LEVELS = ("0.75", "0.50", "0.25")
LAYER_FILES = {level: f"alpha_{str(level).replace('.', 'p')}.owl" for level in map(float, LEVELS)}
ELK_PAIRS = (("qwen3_8b", "football"), ("qwen3_8b", "Neon"))
SEEDS = ("42", "43", "44")
STAGES = ("provisional", "cumulative")
LARGE_DATASET_QUERY_COUNT = 40_000


def read_manifest(path):
    with path.open(newline="") as stream:
        return list(csv.DictReader(stream, delimiter="\t"))


def group_datasets_for_scoring(datasets):
    groups = [[] for _ in range(4)]
    query_counts = [0] * len(groups)
    largest_first = sorted(datasets, key=lambda row: int(row["expected_scored_count"]), reverse=True)

    for row in largest_first:
        job_index = query_counts.index(min(query_counts))
        groups[job_index].append(row["dataset"])
        query_counts[job_index] += int(row["expected_scored_count"])
    return groups


def schedule(models, datasets, models_dir, schedule_job):
    sizes = {row["dataset"]: int(row["expected_scored_count"]) for row in datasets}
    dataset_groups = group_datasets_for_scoring(datasets)
    learning_jobs = []

    for model in models:
        model_key = model["model_key"]
        screening_job = None
        for number, group in enumerate(dataset_groups, start=1):
            run_screen = number == 1
            scoring_job = schedule_job("score", f"score-{model_key}-{number}", {
                "MODEL_KEY": model_key, "MODEL_PATH": models_dir / model_key,
                "MODEL_FAMILY": model["model_family"], "MODEL_REVISION": model["revision"],
                "DATASETS": ":".join(group), "RUN_SCREEN": int(run_screen),
            })

            dependencies = [scoring_job]
            if screening_job is None:
                screening_job = scoring_job
            else:
                dependencies.append(screening_job)

            for dataset in group:
                large = sizes[dataset] >= LARGE_DATASET_QUERY_COUNT
                learning_job = schedule_job(
                    "learn", f"learn-{model_key}-{dataset}",
                    {"MODEL_KEY": model_key, "DATASET": dataset, "HEAP": "24g" if large else "8g"},
                    dependencies=dependencies, options=["--mem=80G" if large else "--mem=32G"],
                )
                learning_jobs.append(learning_job)

    schedule_job("tables", "tables", {}, dependencies=learning_jobs)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run-dir", type=Path, default=ROOT / "runs/experiment",
                        help="new directory for scores, learned ontologies, results and logs")
    parser.add_argument("--pools", type=Path, default=ROOT / "runs/pools",
                        help="directory created by generate_pools.py")
    parser.add_argument("--models-dir", type=Path, default=ROOT / "models",
                        help="directory containing each model snapshot under its model key")
    parser.add_argument("--jar", type=Path, default=ROOT / "java/target/possibilistic-el-all.jar")
    action = parser.add_mutually_exclusive_group()
    action.add_argument("--download-models", action="store_true", help="download the versions in experiments/models.tsv")
    action.add_argument("--submit", action="store_true", help="submit to Slurm (default prints the plan)")
    args = parser.parse_args()

    models = read_manifest(MODELS)
    models_dir = args.models_dir.resolve()
    if args.download_models:
        for model in models:
            subprocess.run(["hf", "download", model["hub_id"], "--revision", model["revision"],
                            "--local-dir", models_dir / model["model_key"]], check=True)
        return

    run = args.run_dir.resolve()
    datasets = read_manifest(DATASETS)
    if args.submit:
        if not os.environ.get("VLLM_VENV"):
            parser.error("Set VLLM_VENV to the scoring environment on the compute nodes.")
        if run.exists():
            parser.error(f"Choose a new --run-dir. Already exists: {run}")

        required = [args.jar, *(models_dir / model["model_key"] for model in models)]
        required.extend(args.pools / pool / (row["dataset"] + ".jsonl")
                        for row in datasets for pool in ("scored", "reconstruction"))
        for path in required:
            if not path.exists():
                parser.error(f"Missing input: {path}")

        run.mkdir(parents=True)
        (run / "logs").mkdir()
        (run / "jobs.tsv").write_text("job_id\tname\n")

    shared_environment = dict(PROJECT_DIR=ROOT, RUN_DIR=run, POOLS=args.pools.resolve(),
                              JAR_PATH=args.jar.resolve())

    def schedule_job(stage, name, variables, dependencies=(), options=()):
        if not args.submit:
            print(f"{name}\t" + (", ".join(dependencies) or "-"))
            return name

        command = ["sbatch", "--parsable", "--export=ALL", "--kill-on-invalid-dep=yes",
                   f"--job-name=pel_{stage}", f"--output={run}/logs/{name}-%j.log", *options]
        if dependencies:
            command.append("--dependency=afterok:" + ":".join(dependencies))
        command.append(str(ROOT / "slurm" / f"{stage}.sh"))

        variables = {**shared_environment, **variables}
        env = {**os.environ, **{key: str(value) for key, value in variables.items()}}
        job_id = subprocess.check_output(command, text=True, env=env).strip().split(";")[0]
        with (run / "jobs.tsv").open("a") as log:
            log.write(f"{job_id}\t{name}\n")
        print(f"{name}\t{job_id}", flush=True)
        return job_id

    try:
        schedule(models, datasets, models_dir, schedule_job)
    except subprocess.CalledProcessError as error:
        parser.exit(1, f"Slurm submission failed ({error.returncode}). Accepted jobs are in {run}/jobs.tsv.\n")


if __name__ == "__main__":
    main()
