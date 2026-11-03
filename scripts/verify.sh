#!/usr/bin/env bash
# Full pre-commit check: cinterop -> compile -> unit tests -> (functional tests).
# On failure it reports which step failed and prints only the tail of the output (to keep context small).
set -uo pipefail

cd "$(git rev-parse --show-toplevel)" || exit 1

# TODO: your cinterop tasks, separated by spaces.
# List them with: ./gradlew tasks --all | grep -i cinterop
CINTEROP_TASKS="cinteropLibsshNative"
# Once you have a functional test task, put its name here (e.g. "functionalTest"). Empty = step skipped.
FUNCTIONAL_TEST_TASK="functionalTest"

LOG="$(mktemp)"
trap 'rm -f "$LOG"' EXIT

run_step() {
  local name="$1"; shift
  echo "==> $name"
  if ! "$@" >"$LOG" 2>&1; then
    echo "!! FAILED at step '$name'. Last 40 lines of output:" >&2
    tail -n 40 "$LOG" >&2
    exit 1
  fi
}

run_step "1/4 cinterop"   ./gradlew --console=plain $CINTEROP_TASKS
run_step "2/4 compile"    ./gradlew --console=plain assemble
run_step "3/4 unit tests" ./gradlew --console=plain allTests
if [ -n "$FUNCTIONAL_TEST_TASK" ]; then
  run_step "4/4 functional tests" ./gradlew --console=plain "$FUNCTIONAL_TEST_TASK"
else
  echo "==> 4/4 functional tests: skipped (not configured)"
fi

echo "OK: all steps passed."
