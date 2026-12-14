import argparse
import csv
import gzip
import sys
from collections import defaultdict
from pathlib import Path

from experiment import PROMPT_DIR, ROOT

sys.path.insert(0, str(ROOT / "python/src"))
from possibilistic_el.io import read_csv


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scores", type=Path, nargs="*", help="saved or newly scored CSV files")
    args = parser.parse_args()

    questions = read_csv(PROMPT_DIR / "questions.csv")
    reference = {row["axiom_id"]: row["entailed"] == "1" for row in questions}
    decisions = defaultdict(dict)
    
    for path in args.scores or [PROMPT_DIR / "scores.csv.gz"]:
        open_file = gzip.open if path.suffix == ".gz" else open
        with open_file(path, "rt") as stream:
            for row in csv.DictReader(stream):
                predictions = decisions[row["comparison"], row["model"], row["prompt"]]
                axiom_id = row["axiom_id"]

                if axiom_id in predictions:
                    raise ValueError(f"Duplicate score for {axiom_id} in {path}")
                predictions[axiom_id] = float(row["logp_positive"]) > float(row["logp_negative"])

    writer = csv.writer(sys.stdout, lineterminator="\n")
    writer.writerow(["comparison", "model", "prompt", "tp", "fp", "fn", "pooled_f1"])

    for key, predictions in decisions.items():
        if reference.keys() != predictions.keys():
            raise ValueError(f"Incomplete query set for {key}")
        
        tp = sum(reference[axiom_id] and positive for axiom_id, positive in predictions.items())
        fp = sum(predictions.values()) - tp
        fn = sum(reference.values()) - tp
        
        pooled_f1 = 2 * tp / (2 * tp + fp + fn)
        writer.writerow([*key, tp, fp, fn, f"{pooled_f1:.6f}"])


if __name__ == "__main__":
    main()
