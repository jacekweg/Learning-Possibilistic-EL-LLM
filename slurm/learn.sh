#!/usr/bin/env bash
#SBATCH --ntasks=1
#SBATCH --cpus-per-task=8
#SBATCH --time=06:00:00

set -euo pipefail

if [[ ${1:-} == --local ]]; then
  target_heap=$HEAP
else
  target_heap=24g
  module purge
  module load Java/17 Python/3.12.3-GCCcore-13.3.0
fi

model_dataset="$MODEL_KEY/$DATASET"
levels=0.75,0.50,0.25
targets="$RUN_DIR/targets/$model_dataset"
reconstruction="$POOLS/reconstruction/$DATASET.jsonl"
restart_options=()

if (( ${SLURM_RESTART_COUNT:-0} > 0 )); then restart_options=(--overwrite); fi
java -Xmx"$target_heap" -jar "$JAR_PATH" build-targets --ontology "$PROJECT_DIR/experiments/ontologies/$DATASET.owl" \
  --scored-pool "$POOLS/scored/$DATASET.jsonl" --scores "$RUN_DIR/scores/$model_dataset/scores.jsonl" \
  --output-dir "$targets" "${restart_options[@]}" --n 1 --levels "$levels"

learn_seed() {
  local seed="$1"
  java -Xmx"$HEAP" -XX:ActiveProcessorCount=2 -jar "$JAR_PATH" learn-layerwise \
    --targets-dir "$targets" --reconstruction-pool "$reconstruction" --seed "$seed" --levels "$levels" \
    --output-dir "$RUN_DIR/hypotheses/$model_dataset/seed_$seed" "${restart_options[@]}"
}

# local replays run one seed at a time
# slurm allocates enough memory for all three
pids=()
for seed in 42 43 44; do
  if [[ ${1:-} == --local ]]; then
    learn_seed "$seed"
  else
    learn_seed "$seed" &
    pids+=("$!")
  fi
done

status=0

for pid in "${pids[@]}"; do wait "$pid" || status=$?; done

if [[ "$status" != 0 ]]; then exit "$status"; fi
"${PYTHON_BIN:-python3}" "$PROJECT_DIR/scripts/evaluate.py" --run-dir "$RUN_DIR" --pools "$POOLS" \
  --model "$MODEL_KEY" --dataset "$DATASET" --jar "$JAR_PATH"
