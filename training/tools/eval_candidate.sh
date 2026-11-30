#!/bin/sh
# usage: eval_candidate.sh <name> <assets-dir>
# Scores one candidate on the private eval set; writes counts and JSON under $WAKE_V5_ROOT/eval.
# Env: WAKE_V5_ROOT (default ~/private-acoustic-fixtures/wake-v5)
#      WAKE_VERIFIER_PY (python with the verifier harness deps; default: the eval venv in
#      ~/private-acoustic-fixtures/wake-verifier-spike)
set -e
NAME="$1"; ASSETS="$2"
ROOT=${WAKE_V5_ROOT:-$HOME/private-acoustic-fixtures/wake-v5}
PRIVATE=$(dirname "$ROOT")
E=$ROOT/eval
PY=${WAKE_VERIFIER_PY:-$HOME/private-acoustic-fixtures/wake-verifier-spike/venv/bin/python}
H=$(cd "$(dirname "$0")/../.." && pwd)
HARNESS=$H/docs/evidence/wake-verifier/harness/wake_eval.py
W=$E/work-$NAME
cd "$H"
$PY "$HARNESS" prepare --private "$PRIVATE" --work "$W" --assets "$ASSETS"
$PY "$HARNESS" engine whisper-tiny-en --private "$PRIVATE" --work "$W"
$PY "$HARNESS" score --work "$W" --out "$E/score-$NAME.json"
$PY "$H/training/tools/wake_threshold_sweep.py" --items "$W/items.json" --verdicts "$W/engine-whisper-tiny-en.jsonl" --low 0.50 --start 0.50 --stop 0.95 --out-csv "$E/sweep-$NAME.csv" --out-md "$E/sweep-$NAME.md"
echo "EVAL_DONE $NAME"
