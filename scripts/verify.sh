#!/usr/bin/env bash
# Runs a test level and keeps its whole output: ./scripts/verify.sh [quick|full], full by default.
# A level is the Gradle task <level>Check in build.gradle.kts; this script only calls it.
# quick also runs the task's own tests, named per branch: git config branch.<branch>.testFilter '<ktest filter>'
set -uo pipefail

cd "$(git rev-parse --show-toplevel)" || exit 1

LEVEL="${1:-full}"

FILTER=""
if [ "$LEVEL" = quick ]; then
  FILTER="$(git config --get "branch.$(git rev-parse --abbrev-ref HEAD).testFilter" || true)"
fi

TASK="${LEVEL}Check"
LOG="build/reports/verify/$LEVEL.log"
mkdir -p "$(dirname "$LOG")"

echo "==> $TASK${FILTER:+, task tests: $FILTER}"
if ! ./gradlew --console=plain "$TASK" ${FILTER:+"-Pfilter=$FILTER"} >"$LOG" 2>&1; then
  echo "!! FAILED: $TASK. Last 40 lines of output:" >&2
  tail -n 40 "$LOG" >&2
  echo "!! The whole output: $LOG" >&2
  exit 1
fi
echo "OK: $TASK passed."
