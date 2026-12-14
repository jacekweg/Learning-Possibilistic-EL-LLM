import argparse
import json
import sys
from collections import Counter, defaultdict
from itertools import product
from pathlib import Path
from statistics import mean

from experiment import DATASETS, ELK_PAIRS, EXPERIMENTS, LEVELS, MODELS, ROOT, SEEDS, STAGES, read_manifest

sys.path.insert(0, str(ROOT / "python/src"))
from possibilistic_el.io import csv_text, read_csv, require, write_csv
from possibilistic_el.reconstruction import grade_recovery_means

COHORTS = ("small", "galen")
METRICS = ("raw_precision", "raw_recall", "raw_f1", "closed_precision", "closed_recall", "closed_f1")


def precision_recall_f1(accepted, true_positives, reference_positives):
    precision = true_positives / accepted if accepted else 0.0
    recall = true_positives / reference_positives if reference_positives else 0.0
    denominator = accepted + reference_positives
    f1 = 2 * true_positives / denominator if denominator else 0.0
    return precision, recall, f1


def check_coverage(records, dimensions):
    keys = {tuple(row[field] for field in dimensions) for row in records}
    expected = set(product(*dimensions.values()))
    require(len(records) == len(keys) and keys == expected, f"Incomplete or duplicate measurements for {tuple(dimensions)}")


def reference_metrics(row):
    positives = int(row["reference_positives"])
    before_closure = precision_recall_f1(int(row["raw_target_size"]), int(row["raw_tp"]), positives)
    after_closure = precision_recall_f1(int(row["closed_target_size"]), int(row["closed_tp"]), positives)
    return dict(zip(METRICS, before_closure + after_closure))


def reference_means(records, cohorts, models):
    groups = defaultdict(list)
    for row in records:
        groups[cohorts[row["dataset"]], row["model"], row["alpha"]].append(reference_metrics(row))

    result = []
    for cohort, model, alpha in product(COHORTS, models, LEVELS):
        group = groups[cohort, model, alpha]
        averages = {key: mean(row[key] for row in group) for key in METRICS}
        result.append(dict(cohort=cohort, model=model, alpha=alpha, datasets=len(group), **averages))
    return result


def positive_role_grade_summary(grades, layers):
    lowest_threshold_rows = {(r["dataset"], r["seed"]): r for r in layers if r["alpha"] == LEVELS[-1]}
    initial_agreement = []
    exact_grade = []
    different_positive_grade = []
    zero_grade = []

    for row in grades:
        positives = int(row["existential_right_target_positives"])
        layer = lowest_threshold_rows[row["dataset"], row["seed"]]
        role_queries = int(layer["existential_right_rows"])

        initial_error = positives / role_queries / int(layer["nonempty_families"]) if role_queries else 0.0

        initial_agreement.append(1 - initial_error)

        if positives:
            correct = int(row["existential_right_exact_positive_grade"])
            missing = int(row["existential_right_zero_for_positive_grade"])
            exact_grade.append(correct / positives)
            different_positive_grade.append((positives - correct - missing) / positives)
            zero_grade.append(missing / positives)

    role_errors = [float(r["cumulative_existential_right_error"]) for r in layers
                   if r["cumulative_existential_right_error"] != ""]

    return dict(initial_final_grade_agreement=mean(initial_agreement),
                cumulative_existential_right_error=mean(role_errors) if role_errors else None,
                runs_with_positive_role_grade=len(exact_grade),
                role_positive_grade_exact=mean(exact_grade) if exact_grade else None,
                role_positive_grade_other_positive=mean(different_positive_grade) if different_positive_grade else None,
                role_positive_grade_zero=mean(zero_grade) if zero_grade else None)


def reconstruction_summary(layers, grades, cohorts, models):
    layer_groups = defaultdict(list)
    grade_groups = defaultdict(list)
    error_changes_by_run = defaultdict(list)

    for row in layers:
        layer_groups[cohorts[row["dataset"]], row["model"]].append(row)
        error_changes_by_run[row["model"], row["dataset"], row["seed"]].append(
            float(row["cumulative_error"]) - float(row["provisional_error"]))

    for row in grades:
        grade_groups[cohorts[row["dataset"]], row["model"]].append(row)

    groups = []
    for cohort, model in product(COHORTS, models):
        model_layers = layer_groups[cohort, model]
        model_runs = grade_groups[cohort, model]
        groups.append(dict(
            cohort=cohort, model=model, layers=len(model_layers),
            provisional_error=mean(float(layer["provisional_error"]) for layer in model_layers),
            cumulative_error=mean(float(layer["cumulative_error"]) for layer in model_layers),
            final_grade_error=mean(float(run["family_balanced_grade_error"]) for run in model_runs),
            **positive_role_grade_summary(model_runs, model_layers),
        ))

    outcomes = Counter()
    for changes in error_changes_by_run.values():
        change = sum(changes)
        if change < 0:
            outcomes["improved"] += 1
        elif change > 0:
            outcomes["worsened"] += 1
        else:
            outcomes["unchanged"] += 1

    summary = dict(
        completed_uncapped_layers=sum(r["level_status"] == "completed" for r in layers),
        layers=len(layers),
        max_updates=max(int(r["refinements"]) for r in layers),
        max_provisional_error=max(float(r["provisional_error"]) for r in layers),
        max_cumulative_error=max(float(r["cumulative_error"]) for r in layers),
        max_false_positive_mass=max(float(r[f"{s}_false_positive_error"]) for r in layers for s in STAGES),
        missed_queries_outside_existential_right_across_both_stages=sum(
            int(r[f"{s}_other_family_misses"]) for r in layers for s in STAGES),
        model_dataset_seed_outcomes={k: outcomes[k] for k in ("improved", "unchanged", "worsened")},
    )
    return groups, summary


def finish_table(lines):
    return "\n".join([*lines, r"\bottomrule", r"\end{tabular}", r"\end{table}"]) + "\n"


def reference_tables(averages, models):
    by_threshold = {(row["cohort"], row["model"], row["alpha"]): row for row in averages}
    headline = [
        r"\begin{table}[htbp]", r"\centering", r"\small", r"\setlength{\tabcolsep}{7pt}",
        r"\begin{tabular}{lrrrr}", r"\toprule",
        r"& \multicolumn{2}{c}{Five small ontologies} & \multicolumn{2}{c}{Ten GALEN modules}\\",
        r"\cmidrule(lr){2-3}\cmidrule(lr){4-5}", r"Model & Before closure & After closure & Before closure & After closure\\", r"\midrule",
    ]

    for model, label in models.items():
        numbers = []
        for cohort, metric in product(("small", "galen"), ("raw_f1", "closed_f1")):
            score = by_threshold[cohort, model, "0.50"][metric]
            best = max(by_threshold[cohort, key, "0.50"][metric] for key in models)
            numbers.append(r"\textbf{" + f"{score:.3f}" + "}" if score == best else f"{score:.3f}")
        headline.append(" & ".join([label, *numbers]) + r"\\")

    lines = [
        r"\begin{table}[htbp]", r"\centering", r"\small", r"\begin{tabular}{llrrrrrr}",
        r"\toprule", r"& & \multicolumn{3}{c}{Before closure} & \multicolumn{3}{c}{After closure}\\",
        r"\cmidrule(lr){3-5}\cmidrule(lr){6-8}",
        r"Model & $\alpha$ & Precision & Recall & F1 & Precision & Recall & F1\\",
    ]

    for cohort, name in (("small", "Five small ontologies"), ("galen", "Ten GALEN modules")):
        lines.extend([r"\midrule", r"\multicolumn{8}{l}{\textit{" + name + r"}}\\"])
        for model, label in models.items():
            for alpha in LEVELS:
                row = by_threshold[cohort, model, alpha]
                values = [f"{row[metric]:.3f}" for metric in METRICS]
                lines.append(" & ".join([label if alpha == LEVELS[0] else "", alpha, *values]) + r"\\")

    return finish_table(headline), finish_table(lines)


def final_grade_table(errors, models):
    agreement = {(r["model"], r["cohort"]): 100 * (1 - r["final_grade_error"]) for r in errors}
    lines = [r"\begin{table}[htbp]", r"\centering", r"\small", r"\begin{tabular}{lrr}", r"\toprule",
             r"Model & Five small ontologies & Ten GALEN modules\\", r"\midrule"]

    for model, name in models.items():
        values = [f"{agreement[model, cohort]:.2f}" for cohort in COHORTS]
        lines.append(" & ".join([name, *values]) + r"\\")

    return finish_table(lines)


def positive_recall_table(layers, cohorts):
    groups = defaultdict(list)
    for row in layers:
        positives = int(row["existential_right_target_positives"])
        if not positives:
            continue
        share = positives / int(row["existential_right_rows"])
        recall = 1 - int(row["cumulative_existential_right_misses"]) / positives
        groups[cohorts[row["dataset"]], share <= 0.20].append(
            (float(row["cumulative_both_no"]), 1 - float(row["cumulative_error"]), recall))

    lines = [r"\begin{table}[htbp]", r"\centering", r"\small", r"\setlength{\tabcolsep}{5pt}",
             r"\begin{tabular}{llrrrr}", r"\toprule",
             r"Dataset group & Positive share $p$ & Layers & Both \textsf{no} & Agreement & Recall\\"]
    for cohort, title in (("small", "Small ontologies"), ("galen", "GALEN modules")):
        lines.append(r"\midrule")

        for sparse, label in ((True, r"$0<p\leq 20\%$"), (False, r"$p>20\%$")):
            values = groups[cohort, sparse]
            both_no, agreement, recall = (100 * mean(column) for column in zip(*values))
            name = title if sparse else " " * len(title)
            lines.append(f"{name} & {label} & {len(values)} & {both_no:.1f} & {agreement:.2f} & {recall:.1f}" + r"\\")

    return finish_table(lines)


def ontology_reconstruction_table(layers, grades, cohorts, models):
    measurements = (("Provisional", layers, "provisional_error"),
                    ("Cumulative", layers, "cumulative_error"),
                    ("Final grade", grades, "family_balanced_grade_error"))
    errors = defaultdict(list)

    for metric, records, field in measurements:
        for row in records:
            errors[row["dataset"], metric, row["model"]].append(float(row[field]))

    model_headers = []
    for name in models.values():
        prefix, separator, size = name.rpartition("-")
        model_headers.append(r"\shortstack[r]{" + prefix + separator + r"\\" + size + "}" if separator else name)
    
    lines = [r"\begin{table}[p]", r"\centering", r"\footnotesize", r"\setlength{\tabcolsep}{3pt}",
             r"\begin{tabular}{@{}llrrrrr@{}}", r"\toprule",
             " & ".join(["Ontology", "Error", *model_headers]) + r"\\"]

    for cohort, title in (("small", "Five small ontologies"), ("galen", "Ten GALEN modules")):
        lines.extend([r"\midrule", r"\multicolumn{7}{@{}l}{\textit{" + title + r"}}\\"])
        for dataset in (d for d in cohorts if cohorts[d] == cohort):
            name = ontology_name(dataset)
            for metric, _, _ in measurements:
                values = [f"{100 * mean(errors[dataset, metric, model]):.3f}" for model in models]
                lines.append(" & ".join([name, metric, *values]) + r"\\")
                name = ""
            lines.append(r"\addlinespace[1pt]")

    return finish_table(lines)


def family_table(layers, grades, cohorts):
    families = {"atomic": r"$A\sqsubseteq B$", "conjunction_left": r"$A\sqcap B\sqsubseteq C$",
                "existential_left": r"$\exists r.A\sqsubseteq B$", "existential_right": r"$A\sqsubseteq\exists r.B$"}
    measurements = {"provisional": layers, "cumulative": layers, "final_grade": grades}
    groups = defaultdict(list)
    for stage, records in measurements.items():
        for row in records:
            for family in families:
                rate = row[f"{stage}_{family}_error"]
                if rate != "":
                    groups[family, cohorts[row["dataset"]], stage].append(float(rate))

    lines = [r"\begin{table}[htbp]", r"\centering", r"\small", r"\setlength{\tabcolsep}{4pt}",
             r"\begin{tabular}{lrrrrrr}", r"\toprule",
             r"& \multicolumn{3}{c}{Five small ontologies} & \multicolumn{3}{c}{Ten GALEN modules}\\",
             r"\cmidrule(lr){2-4}\cmidrule(lr){5-7}",
             r"Query family & Provisional & Cumulative & Final grade & Provisional & Cumulative & Final grade\\",
             r"\midrule"]
    for family, label in families.items():
        means = []
        for cohort, stage in product(COHORTS, measurements):
            rates = groups[family, cohort, stage]
            means.append(f"{100 * mean(rates):.3f}" if rates else "---")
        lines.append(" & ".join([label, *means]) + r"\\")

    return finish_table(lines)


def ontology_name(dataset: str) -> str:
    labels = {"AboveElbowJacketCast": "Above Elbow Jacket Cast", "ProstaglandinDrug": "Prostaglandin Drug",
              "BNFSection13_11": "BNF Section 13.11", "ConeOfTissue": "Cone of Tissue"}
    return labels.get(dataset, dataset[0].upper() + dataset[1:].replace("_", r"\_"))


def ontology_reference_tables(records, cohorts, models):
    scores = {(r["dataset"], r["model"], r["alpha"]): reference_metrics(r) for r in records}
    small = [dataset for dataset in cohorts if cohorts[dataset] == "small"]
    galen = [dataset for dataset in cohorts if cohorts[dataset] == "galen"]
    pages = [("small", small), ("galen-1", galen[:5]), ("galen-2", galen[5:])]

    tables = {}
    for page, datasets in pages:
        lines = [
            r"\begin{table}[p]", r"\centering", r"\footnotesize", r"\setlength{\tabcolsep}{3pt}",
            r"\begin{tabular}{@{}ll*{9}{r}@{}}", r"\toprule",
            " & ".join(["", "", *(r"\multicolumn{3}{c}{$\alpha=" + a + "$}" for a in LEVELS)]) + r"\\",
            r"\cmidrule(lr){3-5}\cmidrule(lr){6-8}\cmidrule(lr){9-11}",
            " & ".join(["Model", "Closure", *(["P", "R", "F1"] * len(LEVELS))]) + r"\\",
        ]

        for dataset in datasets:
            lines.extend([r"\midrule", r"\multicolumn{11}{l}{\textit{" + ontology_name(dataset) + r"}}\\"])
            for model, name in models.items():
                for stage in ("Before", "After"):
                    metrics = METRICS[:3] if stage == "Before" else METRICS[3:]
                    values = [f"{scores[dataset, model, alpha][metric]:.3f}"
                              for alpha in LEVELS for metric in metrics]
                    lines.append(" & ".join([name if stage == "Before" else "", stage, *values]) + r"\\")
        tables[f"reference-{page}.tex"] = finish_table(lines)
    return tables


def collect_results(run, models, datasets):
    for name in ("reference", "layers", "grades", "elk-comparison"):
        pairs = ELK_PAIRS if name == "elk-comparison" else product(models, datasets)
        rows = [row for model, dataset in pairs
                for row in read_csv(run / "metrics" / model / dataset / f"{name}.csv")]
        write_csv(run / "results" / f"{name}.csv", rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="verify summaries and generated tables without writing; "
                        "a clean checkout contains only the summaries")
    parser.add_argument("--run-dir", type=Path, help="collect results and build tables for a completed run")
    args = parser.parse_args()

    root = args.run_dir or EXPERIMENTS
    source = root / "results"
    table_dir = root / "tables"
    summary_dir = table_dir if args.run_dir else source

    models = {r["model_key"]: r["display_name"] for r in read_manifest(MODELS)}
    cohorts = {r["dataset"]: r["cohort"] for r in read_manifest(DATASETS)}
    if args.run_dir and not args.check:
        collect_results(args.run_dir, models, cohorts)

    reference, layers, grades = (read_csv(source / f"{name}.csv") for name in ("reference", "layers", "grades"))
    for row in reference + layers:
        row["alpha"] = f"{float(row['alpha']):.2f}"

    dimensions = {"model": models, "dataset": cohorts}
    check_coverage(reference, dict(dimensions, alpha=LEVELS))
    check_coverage(layers, dict(dimensions, alpha=LEVELS, seed=SEEDS))
    check_coverage(grades, dict(dimensions, seed=SEEDS))

    reference_averages = reference_means(reference, cohorts, models)
    reconstruction_averages, summary = reconstruction_summary(layers, grades, cohorts, models)
    headline, thresholds = reference_tables(reference_averages, models)
    tables = {
        "reference-headline.tex": headline,
        "final-grade-agreement.tex": final_grade_table(reconstruction_averages, models),
        "reference-thresholds.tex": thresholds,
        **ontology_reference_tables(reference, cohorts, models),
        "reconstruction-by-ontology.tex": ontology_reconstruction_table(layers, grades, cohorts, models),
        "reconstruction-by-family.tex": family_table(layers, grades, cohorts),
        "positive-recall.tex": positive_recall_table(layers, cohorts),
    }

    files = {
        summary_dir / "reference-by-cohort.csv": csv_text(reference_averages),
        summary_dir / "reconstruction-by-cohort.csv": csv_text(reconstruction_averages),
        summary_dir / "reconstruction-comparison.csv": csv_text(grade_recovery_means(grades, cohorts)),
        summary_dir / "reconstruction-summary.json": json.dumps(summary, indent=2, allow_nan=False) + "\n",
    }
    if not args.check or args.run_dir or table_dir.exists():
        files.update({table_dir / name: content for name, content in tables.items()})

    if not args.check:
        table_dir.mkdir(parents=True, exist_ok=True)
    
    for path, content in files.items():
        data = content.encode("utf-8")
        if path.is_file() and path.read_bytes() == data:
            continue
        require(not args.check, f"Recalculated results differ at {path}")
        path.write_bytes(data)
    print(f"Calculated tables for {len(reference)} reference comparisons, {len(layers)} layers and {len(grades)} final gradings.")


if __name__ == "__main__":
    main()
