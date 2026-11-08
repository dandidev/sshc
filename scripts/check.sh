#!/usr/bin/env bash
# Runs the tests an event needs: scripts/check.sh <EVENT> [group]
#   TASK <group>  while working on a task: that task's own Gradle group, e.g. TASK screenTest
#   COMMIT        before a commit (sent by .githooks/pre-commit)
#   PUSH          before a push (sent by .githooks/pre-push)
# The groups are defined in build.gradle.kts; this script only knows which one an event runs.
# It prints a short result, and keeps Gradle's whole output in build/reports/check/<EVENT>.log.
#
# Switch for its own tests (scripts/test-check.sh) only:
#   SSHC_CHECK_GRADLE  the command to run instead of ./gradlew

EVENT="${1:-}"

# ---- Which group each event runs

case "$EVENT" in
  TASK) GROUP="${2:?usage: $0 TASK <Gradle group>}" ;;
  COMMIT) GROUP=quickCheck ;;
  PUSH) GROUP=fullCheck ;;
  *)
    echo "usage: $0 TASK <group> | COMMIT | PUSH" >&2
    exit 2
    ;;
esac

# ---- Run it

ROOT="$(git rev-parse --show-toplevel)" || exit 1
GRADLE="${SSHC_CHECK_GRADLE:-$ROOT/gradlew}"
LOG="$ROOT/build/reports/check/$EVENT.log"
mkdir -p "$(dirname "$LOG")"

echo "==> $EVENT: $GROUP"
if ! (cd "$ROOT" && "$GRADLE" --console=plain "$GROUP") >"$LOG" 2>&1; then
  echo "!! $EVENT: $GROUP failed. Last 40 lines; the whole output is in $LOG" >&2
  tail -n 40 "$LOG" >&2
  exit 1
fi
echo "OK: $EVENT: $GROUP passed."
