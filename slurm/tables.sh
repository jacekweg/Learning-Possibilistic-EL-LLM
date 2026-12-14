#!/usr/bin/env bash
#SBATCH --ntasks=1
#SBATCH --cpus-per-task=1
#SBATCH --mem=4G
#SBATCH --time=00:15:00

set -euo pipefail

module purge
module load Python/3.12.3-GCCcore-13.3.0

python3 "$PROJECT_DIR/scripts/reproduce.py" --run-dir "$RUN_DIR"
