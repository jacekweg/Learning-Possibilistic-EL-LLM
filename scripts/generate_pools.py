"""Build each ontology's scoring and reconstruction pools"""

import argparse
import json
import subprocess
import sys
import tempfile
from pathlib import Path

from experiment import DATASETS, EXPERIMENTS, ROOT, read_manifest

sys.path.insert(0, str(ROOT / "python/src"))
from possibilistic_el.io import sha256_file


def verify_pool_hash(path, expected):
    if sha256_file(path) != expected:
        raise ValueError(f"Digest differs from the reported input: {path}")


def generate_query_pools(dataset, output, jar):
    """Check existing pools against the saved hashes and build any missing ones"""
    source = EXPERIMENTS / "ontologies" / f"{dataset}.owl"
    metadata = json.loads((EXPERIMENTS / "labels" / dataset / "metadata.json").read_bytes())
    for kind in ("scored", "reconstruction"):
        pool = output / kind / f"{dataset}.jsonl"
        pool.parent.mkdir(parents=True, exist_ok=True)
        expected = metadata[kind]["pool_sha256"]
        if pool.exists():
            verify_pool_hash(pool, expected)
            continue

        with tempfile.TemporaryDirectory(dir=pool.parent) as work:
            staged = Path(work) / pool.name
            subprocess.run(["java", "-Xmx12g", "-jar", jar, f"export-{kind}-pool", "--ontology", source,
                            "--name", dataset, "--output", staged], check=True)
            verify_pool_hash(staged, expected)
            staged.replace(pool)
    print(f"Exported {dataset}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=ROOT / "runs/pools")
    parser.add_argument("--jar", type=Path, default=ROOT / "java/target/possibilistic-el-all.jar")
    datasets = [row["dataset"] for row in read_manifest(DATASETS)]
    parser.add_argument("--dataset", action="append", choices=datasets, help="prepare a named dataset (default: all)")
    args = parser.parse_args()

    jar = args.jar.resolve(strict=True)
    for dataset in args.dataset or datasets:
        generate_query_pools(dataset, args.output, jar)


if __name__ == "__main__":
    main()
