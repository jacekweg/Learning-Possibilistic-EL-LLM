import unittest
from itertools import product
from pathlib import Path

import experiment


class ExperimentPlanTest(unittest.TestCase):
    def test_every_model_and_dataset_is_scored_and_learned_once(self):
        models = experiment.read_manifest(experiment.MODELS)
        datasets = experiment.read_manifest(experiment.DATASETS)
        expected = list(product([m["model_key"] for m in models], [d["dataset"] for d in datasets]))
        self.assertEqual(len(set(expected)), 75)

        jobs = {}

        def record(stage, name, variables, dependencies=(), options=()):
            self.assertNotIn(name, jobs)
            jobs[name] = (stage, variables, dependencies)
            return name

        experiment.schedule(models, datasets, Path("/models"), record)
        
        scores = {name: env for name, (stage, env, _) in jobs.items() if stage == "score"}
        learners = {name: (env, deps) for name, (stage, env, deps) in jobs.items() if stage == "learn"}
        
        scored = [(env["MODEL_KEY"], dataset) for env in scores.values() for dataset in env["DATASETS"].split(":")]
        learned = [(env["MODEL_KEY"], env["DATASET"]) for env, _ in learners.values()]

        self.assertCountEqual(scored, expected)
        self.assertCountEqual(learned, expected)

        for env, dependencies in learners.values():
            inputs = [scores[job] for job in dependencies]
            self.assertTrue(all(job["MODEL_KEY"] == env["MODEL_KEY"] for job in inputs))
            self.assertTrue(any(env["DATASET"] in job["DATASETS"].split(":") for job in inputs))
            self.assertTrue(any(job["RUN_SCREEN"] for job in inputs))
        self.assertCountEqual(jobs["tables"][2], learners)
