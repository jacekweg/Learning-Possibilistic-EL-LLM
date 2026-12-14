#!/usr/bin/env bash
#SBATCH --partition=accel
#SBATCH --gpus=h200_nvl:1
#SBATCH --nodes=1
#SBATCH --ntasks=1
#SBATCH --cpus-per-task=8
#SBATCH --mem=96G
#SBATCH --time=06:00:00
set -euo pipefail

module purge
module load Python/3.12.3-GCCcore-13.3.0 CUDA/12.8.0

source "$VLLM_VENV/bin/activate"

export PYTHONPATH="$PROJECT_DIR/python/src"
export TOKENIZERS_PARALLELISM=false TORCHDYNAMO_DISABLE=1 VLLM_USE_V1=1
export PYTORCH_CUDA_ALLOC_CONF=expandable_segments:True VLLM_ENABLE_V1_MULTIPROCESSING=0

IFS=: read -r -a datasets <<< "$DATASETS"
args=(--model-key "$MODEL_KEY" --model "$MODEL_PATH" --model-family "$MODEL_FAMILY"
      --revision "$MODEL_REVISION" --local-files-only
      --run-dir "$RUN_DIR" --pools "$POOLS" --datasets "${datasets[@]}")
if [[ "$RUN_SCREEN" == 1 ]]; then
  args+=(--admit "$PROJECT_DIR/experiments/admission-questions.jsonl")
fi

python -m possibilistic_el.score "${args[@]}"
