# Learning possibilistic EL terminologies from large language models

Five language models scored candidate axioms for five small ontologies and ten GALEN modules. We use those scores to build a target ontology at each certainty level (0.75, 0.50 and 0.25).

The [results](experiments/results/) cover two comparisons.

- Reference agreement (`reference.csv`) compares the model's predictions before and after logical closure with what follows from the original ontology.
- Reconstruction compares the learned ontology with the target built from the model's scores at each certainty level (`layers.csv`) and by final grade (`grades.csv`).

We ran the experiments on the Fox high-performance computing (HPC) cluster. We recommend a similar GPU cluster for rerunning the full experiment.

## Repository overview

| Folder | What it contains |
| --- | --- |
| `experiments/` | Ontologies, prompts, reference labels, scores and results. `models.tsv` and `datasets.tsv` list the models and datasets |
| `java/` | Query generation, target construction and learning |
| `python/` | Model scoring and evaluation |
| `scripts/` | Commands to run experiments, replay saved scores and generate tables |
| `slurm/` | Job scripts for the Fox cluster |
| `third_party/` | [ExactLearner+LLM](https://github.com/MatteoMagnini/ExactLearner-LLM/tree/4f1e22a7e3d2281f5ffea3152e2970952bd45577) code for refining hypotheses |

## Check the results

Run these commands from the repository root with Python 3.10 or newer. They use the saved data and need no GPU.

| Command | What it does |
| --- | --- |
| `python3 scripts/reproduce.py --check` | Verify the summaries and any tables already generated |
| `make tables` | Generate nine LaTeX tables in `experiments/tables/` |
| `python3 scripts/compare_prompts.py` | Calculate F1 for each prompt and model on the 739 statements in `experiments/prompts/` |
| `python3 scripts/compare_reconstruction.py` | Recompute grade accuracy from `learned-ontologies.zip` and `scores.zip` in `experiments/results/` |

## Replay learning on a CPU

With Java 17, Maven, Make and Bash, try Qwen3-8B on University.

```sh
make package
python3 scripts/replay.py --model qwen3_8b --dataset university --run-dir runs/replay-university
```

The script rebuilds the targets from `experiments/results/scores.zip` and runs the learner with seeds 42, 43 and 44. Look in `runs/replay-university/metrics/qwen3_8b/university/grades.csv`. For seed 42, the learner and target should disagree on **one of 441** final grades.

Use a new run directory each time. Omit `--model` and `--dataset` to replay all 75 combinations. A full run also generates the tables and `results/elk-comparison.csv`. To rebuild them from a completed run, use `python3 scripts/reproduce.py --run-dir PATH`.

Run `make test` for the Java and Python tests.

## Run fresh scoring on Fox

The commands below use Fox's software modules and Slurm configuration. Each scoring job requests one H200 NVL GPU. Run `python3 scripts/experiment.py` to preview the jobs.

Build the Java application with `make package` and generate the queries with `python3 scripts/generate_pools.py`. On a setup node with access to the models on Hugging Face, run the following in Bash.

```bash
module load Python/3.12.3-GCCcore-13.3.0 CUDA/12.8.0
export VLLM_VENV="$PWD/.venv"
unset PYTHONPATH
python -m venv "$VLLM_VENV"
source "$VLLM_VENV/bin/activate"
python -m pip install -r scripts/requirements.txt
python scripts/experiment.py --download-models
```

Skip the last command if `models/` already contains the versions listed in `experiments/models.tsv`.

Set `SBATCH_ACCOUNT` to your Slurm allocation and keep `VLLM_VENV` exported when submitting.

```sh
python3 scripts/experiment.py --run-dir runs/replication --submit
```

To rescore prompts separately, activate the same environment on a GPU node and run `python3 scripts/rescore_prompts.py --help` for the choices.
