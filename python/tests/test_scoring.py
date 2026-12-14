import math
import sys
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from possibilistic_el.possibility import necessity_from_binary_probability, normalized_scores
from possibilistic_el.score import assess_screen
from possibilistic_el.scoring import YesNoScorer, score_candidates


class Tokenizer:
    def apply_chat_template(self, messages, **options):
        return messages[0]["content"] + " Answer: "

    def encode(self, text, add_special_tokens):
        ids = {"Q?": 1, "Answer:": 2, "Yes": 4, "No": 3, "True": 6, "False": 5}
        return [ids[word] for word in text.split()]


class ScoringTest(unittest.TestCase):
    @patch.dict(sys.modules, {"vllm": SimpleNamespace(TokensPrompt=dict, SamplingParams=dict)})
    def test_answer_log_probabilities_follow_the_requested_order(self):
        probabilities = {3: 0.1, 4: 0.4, 5: 0.2, 6: 0.05}

        def generate(requests, params, use_tqdm):
            self.assertEqual(requests, [{"prompt_token_ids": [1, 2]}])
            ids = params["extra_args"]["candidate_ids"]
            self.assertEqual(params["logprobs"], len(ids))
            step = {i: SimpleNamespace(logprob=math.log(probabilities[i])) for i in ids}
            return [SimpleNamespace(prompt_token_ids=[1, 2], outputs=[SimpleNamespace(logprobs=[step])])]

        engine = SimpleNamespace(generate=generate)
        row, = YesNoScorer(engine, Tokenizer()).score(["Q?"], include_tokens=True)

        self.assertEqual((row["logp_yes"], row["logp_no"]), (math.log(0.4), math.log(0.1)))
        self.assertAlmostEqual(row["p_yes"], 0.8)
        self.assertAlmostEqual(row["log_pair_mass"], math.log(0.5))

        answers = ("Yes", "No", "True", "False")
        (_, ids, scores), = score_candidates(engine, Tokenizer(), ["Q? Answer: "], answers)

        self.assertEqual(ids, [4, 3, 6, 5])
        self.assertEqual(scores, tuple(map(math.log, (0.4, 0.1, 0.05, 0.2))))

    def test_normalization_and_necessity_thresholds(self):
        yes, no, mass = normalized_scores(-1000, -1000)
        self.assertEqual((yes, no), (0.5, 0.5))
        self.assertAlmostEqual(mass, -1000 + math.log(2))
        
        yes, no, _ = normalized_scores(-1004, -1000)
        self.assertAlmostEqual(yes / no, math.exp(-4))

        for p, grade in [(0, 0), (0.5, 0), (0.625, 0.25), (0.75, 0.5), (0.875, 0.75), (1, 1)]:
            self.assertEqual(necessity_from_binary_probability(p), grade)

    def test_model_screen_uses_the_median_of_twenty_distinct_questions(self):
        for below_limit, passed in [(9, True), (11, False)]:
            rows = [dict(axiom_id=str(i), log_pair_mass=-100 if i < below_limit else math.log(1e-6))
                    for i in range(20)]
            self.assertEqual(assess_screen(rows)["passed"], passed)

        for invalid in (rows[:-1], rows[:-1] + [rows[0]]):
            with self.assertRaises(ValueError):
                assess_screen(invalid)
