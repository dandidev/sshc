#!/usr/bin/env bash
# Full pre-commit check: cinterop -> compile -> unit tests -> (functional tests) -> screen tests.
# On failure it reports which step failed and prints only the tail of the output (to keep context small).
set -uo pipefail

cd "$(git rev-parse --show-toplevel)" || exit 1

CINTEROP_TASKS="cinteropLibsshNative cinteropShutdownsignalNative"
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

run_step "1/5 cinterop"   ./gradlew --console=plain $CINTEROP_TASKS
run_step "2/5 compile"    ./gradlew --console=plain assemble
run_step "3/5 unit tests" ./gradlew --console=plain allTests
if [ -n "$FUNCTIONAL_TEST_TASK" ]; then
  run_step "4/5 functional tests" ./gradlew --console=plain "$FUNCTIONAL_TEST_TASK"
else
  echo "==> 4/5 functional tests: skipped (not configured)"
fi

# What users see in a real terminal. These tools must be on the machine: a missing one is a failure, not a skip.
for tool in tmux rlwrap ssh ssh-keygen; do
  if ! command -v "$tool" >/dev/null; then
    echo "!! FAILED at step '5/5 screen tests': $tool isn't installed" >&2
    exit 1
  fi
done
run_step "5/5 screen tests" ./gradlew --console=plain screenTest

echo "OK: all steps passed."
