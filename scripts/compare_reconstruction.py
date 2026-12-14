import csv
import io
import sys
from zipfile import ZipFile

from experiment import DATASETS, EXPERIMENTS, LAYER_FILES, MODELS, ROOT, SEEDS, read_manifest

sys.path.insert(0, str(ROOT / "python/src"))
from possibilistic_el.closure import closure_from_owl, pool_queries
from possibilistic_el.io import csv_text
from possibilistic_el.reconstruction import grade_recovery, grade_recovery_means, role_grade_groups, role_queries


def read_layers(archive, prefix):
    return {level: closure_from_owl(archive.read(f"{prefix}_{name}")) for level, name in LAYER_FILES.items()}


def archive_comparisons(dataset, models, ontologies, scores):
    filename = LAYER_FILES[max(LAYER_FILES)]
    signature = closure_from_owl(ontologies.read(f"{models[0]}/{dataset}/target_{filename}"))
    queries = role_queries(pool_queries(signature, "scored"))

    with scores.open(f"{dataset}.csv") as member:
        score_rows = {row["axiom_id"]: row for row in csv.DictReader(io.TextIOWrapper(member, encoding="utf-8"))
                      if row["axiom_id"] in queries}

    for model in models:
        target = read_layers(ontologies, f"{model}/{dataset}/target")
        probabilities = {axiom_id: float(row[model]) for axiom_id, row in score_rows.items()}
        groups = role_grade_groups(target, queries, probabilities)
        for seed in SEEDS:
            learned = read_layers(ontologies, f"{model}/{dataset}/seed_{seed}/cumulative")
            yield dict(model=model, dataset=dataset, seed=seed, **grade_recovery(learned, groups))


def main():
    results = EXPERIMENTS / "results"
    cohorts = {row["dataset"]: row["cohort"] for row in read_manifest(DATASETS)}
    models = [row["model_key"] for row in read_manifest(MODELS)]

    records = []
    with ZipFile(results / "learned-ontologies.zip") as ontologies, ZipFile(results / "scores.zip") as scores:
        for dataset in cohorts:
            records.extend(archive_comparisons(dataset, models, ontologies, scores))
    print(csv_text(grade_recovery_means(records, cohorts)), end="")


if __name__ == "__main__":
    main()
