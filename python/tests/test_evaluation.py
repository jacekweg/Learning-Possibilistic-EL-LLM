import json
import tempfile
import unittest
from pathlib import Path

from possibilistic_el.closure import compute_closure, family_sizes
from possibilistic_el.reconstruction import grade_summary, layer_disagreement
from possibilistic_el.reference_agreement import reference_rows
from reproduce import precision_recall_f1


class EvaluationTest(unittest.TestCase):
    def test_reference_agreement_before_and_after_closure(self):
        # At 0.50 the scores accept A ⊑ B and B ⊑ C. Closure adds A ⊑ C
        queries = {"AB": ("atomic", 0, -1, 1), "BC": ("atomic", 1, -1, 2), "AC": ("atomic", 0, -1, 2)}
        probabilities = {"AB": 0.9, "BC": 0.75, "AC": 0.4}
        reference_ids = {"AB", "AC"}

        classes = ("A", "B", "C")
        a, b, c = 1, 2, 4  # one bit per class
        high = compute_closure(classes, (), [a | b, b, c], [[], [], []])
        middle = compute_closure(classes, (), [a | b, b | c, c], [[], [], []])
        targets = {0.75: high, 0.50: middle, 0.25: middle}

        cuts = [dict(alpha=level, raw_cut_size=size) for level, size in [(0.75, 1), (0.50, 2), (0.25, 2)]]
        report = dict(n=1, cuts=cuts, source_ontology_sha256="owl", scored_pool_sha256="pool", scores_sha256="scores")
        metadata = dict(admitted_sha256="owl", scored=dict(pool_sha256="pool", rows=3))
        with tempfile.TemporaryDirectory() as directory:
            run = Path(directory)
            path = run / "targets/model/example/targets_report.json"
            path.parent.mkdir(parents=True)
            path.write_text(json.dumps(report))
            _, row, _ = reference_rows(run, "model", "example", queries=queries, targets=targets,
                                       score_data=(probabilities, "scores"), reference=(metadata, reference_ids))

        before = precision_recall_f1(row["raw_target_size"], row["raw_tp"], row["reference_positives"])
        after = precision_recall_f1(row["closed_target_size"], row["closed_tp"], row["reference_positives"])
        self.assertEqual(before, (0.5, 0.5, 0.5))
        self.assertEqual(after, (2 / 3, 1.0, 0.8))

    def test_reconstruction_counts_each_incorrect_grade_once(self):
        a, b = 1, 2

        def layer(filler=None):
            # all layers contain A ⊑ B, so A ⊑ ∃r.A also implies A ⊑ ∃r.B
            edges = [(0, filler)] if filler else []
            return compute_closure(("A", "B"), ("r",), [a | b, b], [edges, []])

        target = layer(a)
        sizes = family_sizes(target)

        # the learner misses A ⊑ ∃r.A entirely and learns A ⊑ ∃r.B only at 0.25
        learned = [layer(), layer(), layer(b)]
        layers = [layer_disagreement(target, hypothesis, sizes, "cumulative") for hypothesis in learned]
        self.assertEqual([row["cumulative_existential_right_misses"] for row, _ in layers], [2, 2, 1])

        errors = [masks for _, masks in layers]
        result = grade_summary("model", "example", 42, errors, sizes, target.family_masks["existential_right"])
        self.assertEqual(result["wrong_grade_queries"], 2)
        self.assertEqual(result["existential_right_target_positives"], 2)
        self.assertEqual(result["existential_right_zero_for_positive_grade"], 1)
        self.assertEqual(result["existential_right_exact_positive_grade"], 0)

        # only one of the three nonempty families has errors, on two of its four queries
        self.assertAlmostEqual(result["family_balanced_grade_error"], (2 / 4) / 3)
