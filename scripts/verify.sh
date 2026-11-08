#!/usr/bin/env bash
# The checks at each test level, step by step: ./scripts/verify.sh [quick|full], full by default.
#   quick (before each commit): cinterop -> compile -> unit tests -> hook tests -> the task's own tests
#   full (before a pull request): cinterop -> compile -> unit tests -> hook tests -> functional tests -> screen tests
# The task's own tests are a ktest filter kept per branch:
#   git config branch.<branch>.testFilter '*ScreenTest*:*ChatFunctionalTest*'
# On failure it names the step, prints the last lines, and keeps the whole output in build/reports/verify/.
# A new level is one more case below, a Gradle task in build.gradle.kts, and a line in .claude/hooks/check-level.sh.
set -uo pipefail

cd "$(git rev-parse --show-toplevel)" || exit 1

LEVEL="${1:-full}"
CINTEROP_TASKS="cinteropLibsshNative cinteropShutdownsignalNative"
LOG_DIR="build/reports/verify"
LOG="$LOG_DIR/$LEVEL.log"
STEP_LOG="$(mktemp)"
trap 'rm -f "$STEP_LOG"' EXIT

case "$LEVEL" in
  quick)
    BRANCH="$(git rev-parse --abbrev-ref HEAD)"
    FILTER="$(git config --get "branch.$BRANCH.testFilter" || true)"
    STEPS=("cinterop" "compile" "unit tests" "hook tests")
    if [ -n "$FILTER" ]; then STEPS+=("task tests"); fi
    ;;
  full)
    STEPS=("cinterop" "compile" "unit tests" "hook tests" "functional tests" "screen tests")
    ;;
  *)
    echo "usage: $0 [quick|full]" >&2
    exit 2
    ;;
esac

mkdir -p "$LOG_DIR"
: >"$LOG"

run_step() {
  local number="$1" name="$2"; shift 2
  echo "==> $number/${#STEPS[@]} $name"
  echo "==> $number/${#STEPS[@]} $name" >>"$LOG"
  "$@" >"$STEP_LOG" 2>&1
  local status=$?
  cat "$STEP_LOG" >>"$LOG"
  if [ $status -ne 0 ]; then
    echo "!! FAILED at step '$name' ($LEVEL). Last 40 lines of output:" >&2
    tail -n 40 "$STEP_LOG" >&2
    echo "!! The whole output: $LOG" >&2
    exit 1
  fi
}

number=0
for step in "${STEPS[@]}"; do
  number=$((number + 1))
  case "$step" in
    "cinterop")         run_step $number "$step" ./gradlew --console=plain $CINTEROP_TASKS ;;
    "compile")          run_step $number "$step" ./gradlew --console=plain assemble ;;
    "unit tests")       run_step $number "$step" ./gradlew --console=plain allTests ;;
    "hook tests")       run_step $number "$step" ./gradlew --console=plain hookTest ;;
    "task tests")       run_step $number "$step ($FILTER)" ./gradlew --console=plain taskTest "-Pfilter=$FILTER" ;;
    "functional tests") run_step $number "$step" ./gradlew --console=plain functionalTest ;;
    "screen tests")     run_step $number "$step" ./gradlew --console=plain screenTest ;;
  esac
done

echo "OK: all $LEVEL steps passed."
