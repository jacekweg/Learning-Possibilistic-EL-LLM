import argparse
import json
import math
import os
import platform
import time
import uuid
from dataclasses import dataclass
from itertools import islice
from pathlib import Path
from statistics import median
from typing import Any, Sequence

from .io import atomic_output, atomic_write_json, read_jsonl, sha256_file
from .scoring import CANDIDATE_SETTINGS, YesNoScorer

SCREEN_SIZE = 20
MIN_PAIR_MASS = 1e-6


@dataclass(frozen=True)
class DatasetSpec:
    name: str
    input_path: Path
    output_path: Path
    metrics_path: Path
    admission: bool = False


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run-dir", type=Path, required=True)
    parser.add_argument("--pools", type=Path, required=True)
    parser.add_argument("--datasets", nargs="+", required=True, metavar="NAME")
    parser.add_argument("--admit", type=Path, metavar="QUESTIONS",
                        help=f"Check the model on {SCREEN_SIZE} questions before scoring the datasets.")
    parser.add_argument("--model-key", required=True)
    parser.add_argument("--model", required=True)
    parser.add_argument("--revision")
    parser.add_argument("--model-family", choices=["qwen", "llama", "gemma"], required=True)
    parser.add_argument("--batch-size", type=int, default=256)
    parser.add_argument("--max-model-len", type=int, default=512)
    parser.add_argument("--gpu-memory-utilization", type=float, default=0.90)
    parser.add_argument("--local-files-only", action="store_true")

    args = parser.parse_args(argv)
    if args.batch_size < 1:
        parser.error("Batch size must be positive")
    return args


def model_settings(args):
    return dict(dtype="bfloat16", tensor_parallel_size=1, seed=42, enforce_eager=True, enable_prefix_caching=True,
                max_model_len=args.max_model_len, gpu_memory_utilization=args.gpu_memory_utilization)


def load_vllm(args: argparse.Namespace) -> tuple[Any, Any, dict[str, Any]]:
    if args.local_files_only:
        os.environ["HF_HUB_OFFLINE"] = "1"

    import torch.version
    import tokenizers
    import transformers
    import vllm

    gemma_options: dict[str, Any] = {}
    if args.model_family == "gemma":
        # our prompts are all text, so Gemma can skip image profiling and caching
        gemma_options = dict(limit_mm_per_prompt={"image": 0}, mm_processor_cache_gb=0, skip_mm_profiling=True)

    llm = vllm.LLM(
        model=args.model, tokenizer=args.model, revision=args.revision, tokenizer_revision=args.revision,
        **model_settings(args), **CANDIDATE_SETTINGS, **gemma_options,
    )

    environment = {
        "python": platform.python_version(),
        "torch": torch.__version__,
        "transformers": transformers.__version__,
        "tokenizers": tokenizers.__version__,
        "vllm": vllm.__version__,
        "cuda_version": torch.version.cuda,
        "gpus": [torch.cuda.get_device_name(index) for index in range(torch.cuda.device_count())],
    }
    return llm, llm.get_tokenizer(), environment


def dataset_specs(args):
    specs = []
    if args.admit:
        directory = args.run_dir / "admission" / args.model_key
        specs.append(DatasetSpec("admission", args.admit, directory / "answers.jsonl",
                                 directory / "report.json", admission=True))

    for name in args.datasets:
        pair = Path(args.model_key, name)
        specs.append(DatasetSpec(name, args.pools / "scored" / f"{name}.jsonl",
                                 args.run_dir / "scores" / pair / "scores.jsonl",
                                 args.run_dir / "metrics" / pair / "scoring.json"))

    outputs = [path.resolve() for spec in specs for path in (spec.output_path, spec.metrics_path)]
    if len(set(outputs)) != len(outputs) or set(outputs) & {s.input_path.resolve() for s in specs}:
        raise ValueError("Input and output paths must be distinct")
    if len({s.name for s in specs}) != len(specs):
        raise ValueError("Each dataset may occur only once")
    return specs


def completed_on_previous_attempt(spec, args):
    if not spec.output_path.exists() and not spec.metrics_path.exists():
        return False

    job_id = os.environ.get("SLURM_JOB_ID")
    if not job_id or int(os.environ.get("SLURM_RESTART_COUNT", 0)) < 1:
        raise FileExistsError(f"Existing scoring output: {spec.output_path} or {spec.metrics_path}")

    if not spec.metrics_path.exists():
        # the job may have stopped after saving the scores but before writing the report
        with spec.output_path.open() as stream:
            first = json.loads(stream.readline())
        if (first.get("slurm_job_id") != job_id or first.get("model") != args.model
                or first.get("model_revision") != args.revision or first.get("dataset") != spec.name):
            raise ValueError(f"Orphaned score file belongs to another job, model or dataset: {spec.output_path}")
        spec.output_path.unlink()
        return False

    report = json.loads(spec.metrics_path.read_bytes())
    expected = {"slurm_job_id": job_id, "model": args.model_key, "model_path": args.model,
                "model_revision": args.revision, "dataset": spec.name,
                "input_sha256": sha256_file(spec.input_path), "output_sha256": sha256_file(spec.output_path)}
    if any(report.get(key) != value for key, value in expected.items()) or (spec.admission and not report["passed"]):
        raise ValueError(f"Saved scores do not belong to this run or the input has changed: {spec.output_path}")
    return True


def assess_screen(rows):
    if len(rows) != SCREEN_SIZE or len({row["axiom_id"] for row in rows}) != SCREEN_SIZE:
        raise ValueError(f"Expected {SCREEN_SIZE} distinct screening questions")
    
    median_log_mass = median(row["log_pair_mass"] for row in rows)
    
    return dict(median_log_pair_mass=median_log_mass, minimum_median_pair_mass=MIN_PAIR_MASS,
                passed=median_log_mass >= math.log(MIN_PAIR_MASS))


def score_dataset(spec, scorer, args, *, model_load_seconds, environment):
    queries = read_jsonl(spec.input_path)
    if spec.admission:
        queries = islice(queries, SCREEN_SIZE)

    run_id = str(uuid.uuid4())
    score_metadata = dict(score_schema_version=2, cache_fingerprint=run_id, run_kind="final")
    started = time.perf_counter()
    count = 0
    screening_answers = []

    with atomic_output(spec.output_path, overwrite=False) as out:
        while batch := list(islice(queries, args.batch_size)):
            if any(row["schema_version"] != 4 or row["pool_kind"] != "scored" for row in batch):
                raise ValueError(f"Expected version 4 scored queries in {spec.input_path}")
            if not spec.admission and any(row["dataset"] != spec.name for row in batch):
                raise ValueError(f"Unexpected dataset in {spec.input_path}")

            prompts = [row["rendered_prompt"] for row in batch]
            scores = scorer.score(prompts, include_tokens=spec.admission)
            for query, score in zip(batch, scores, strict=True):
                record = dict(axiom_id=query["axiom_id"], **score_metadata, **score)
                if spec.admission:
                    screening_answers.append(record)
                if count == 0:
                    # the first row lets a restarted job recognize its own scores without a report
                    record.update(slurm_job_id=os.environ.get("SLURM_JOB_ID"), model=args.model,
                                  model_revision=args.revision, dataset=spec.name)
                out.write(json.dumps(record, ensure_ascii=False, allow_nan=False, separators=(",", ":")) + "\n")
                count += 1
        if not count:
            raise ValueError(f"Empty scoring input: {spec.input_path}")

    elapsed = time.perf_counter() - started
    try:
        metrics = dict(status="complete", model=args.model_key, model_path=args.model, model_revision=args.revision,
                       dataset=spec.name, records=count, cache_fingerprint=run_id, model_family=args.model_family,
                       backend="vllm", scoring_method="next_token", batch_size=args.batch_size, **model_settings(args),
                       add_generation_prompt=True, add_special_tokens=False,
                       enable_thinking=False if args.model_family == "qwen" else None,
                       model_load_runtime_seconds_shared=model_load_seconds,
                       scoring_runtime_seconds=elapsed, slurm_job_id=os.environ.get("SLURM_JOB_ID"),
                       environment=environment, input_sha256=sha256_file(spec.input_path), output_sha256=sha256_file(spec.output_path))
        if spec.admission:
            metrics.update(assess_screen(screening_answers))
        atomic_write_json(spec.metrics_path, metrics)
    except Exception:
        spec.output_path.unlink()
        raise

    if spec.admission and not metrics["passed"]:
        raise ValueError(f"Median Yes/No probability mass below {MIN_PAIR_MASS} for {args.model_key}")


def main(argv: Sequence[str] | None = None):
    args = parse_args(argv)
    pending = [spec for spec in dataset_specs(args) if not completed_on_previous_attempt(spec, args)]
    if not pending:
        return

    started = time.perf_counter()
    llm, tokenizer, environment = load_vllm(args)
    load_seconds = time.perf_counter() - started
    scorer = YesNoScorer(llm, tokenizer, enable_thinking=False if args.model_family == "qwen" else None)
    for spec in pending:
        score_dataset(spec, scorer, args, model_load_seconds=load_seconds, environment=environment)
        print(f"Scored {args.model_key} on {spec.name}: {spec.output_path}", flush=True)


if __name__ == "__main__":
    main()
