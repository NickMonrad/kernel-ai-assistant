#!/usr/bin/env bash
# Runs a Gradle command and retries it after an HTTP 429 from Maven Central (#2983).
#
# Usage: bash scripts/retry_gradle_on_429.sh ./gradlew --continue <tasks...>
#
# A run is retried only when its output shows "status code 429" and no test failed or crashed (no "tests completed",
# "There were failing tests", "finished with non-zero exit value" (a crashed test JVM) or "Lint found" (lint errors) line).
# A real failure therefore fails at once. Up to three attempts; the waits are
# 60 s, then 120 s. The output of every attempt is streamed and kept in $RUNNER_TEMP (or $TMPDIR, or /tmp).
set -uo pipefail

if [ "$#" -eq 0 ]; then
  echo "usage: $0 <command> [args...]" >&2
  exit 2
fi

LOG_DIR="${RUNNER_TEMP:-${TMPDIR:-/tmp}}"
MAX_ATTEMPTS=3

for attempt in $(seq 1 "$MAX_ATTEMPTS"); do
  log="$LOG_DIR/gradle-attempt-$attempt.log"
  status=0
  # pipefail makes the pipeline's status the command's status.
  "$@" 2>&1 | tee "$log" || status=$?
  if [ "$status" -eq 0 ]; then
    exit 0
  fi
  if [ "$attempt" -lt "$MAX_ATTEMPTS" ] \
    && grep -q "status code 429" "$log" \
    && ! grep -q "tests completed\|There were failing tests\|finished with non-zero exit value\|Lint found" "$log"; then
    wait_s=$((attempt * 60))
    echo "::warning::Maven Central answered 429 (attempt $attempt of $MAX_ATTEMPTS); retrying after ${wait_s}s"
    sleep "$wait_s"
    continue
  fi
  exit "$status"
done
