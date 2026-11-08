#!/usr/bin/env bash
# Claude Code PreToolUse hook: before a Bash command runs, it runs the Gradle check the command needs.
#   gh pr create                                   -> ./gradlew fullCheck
#   git push to a branch with an open pull request -> ./gradlew fullCheck
#   git commit                                     -> ./gradlew quickCheck
# What each check runs is defined in build.gradle.kts. A failed check blocks the command (exit code 2),
# and its whole output stays in build/reports/check/<task>.log.
#
# Switches for its own tests (scripts/test-check-level.sh) only:
#   SSHC_HOOK_GRADLE    the command to run instead of ./gradlew; it gets the task name
#   SSHC_HOOK_PR_STATE  the pull request state to assume instead of asking gh: OPEN, MERGED, or empty

ROOT="$(git rev-parse --show-toplevel 2>/dev/null)" || exit 0
GRADLE="${SSHC_HOOK_GRADLE:-$ROOT/gradlew}"

# ---- 1. The command about to run, from the JSON that Claude Code passes on stdin

COMMAND="$(python3 -c 'import json, sys; print(json.load(sys.stdin).get("tool_input", {}).get("command", ""))')" || {
  echo "check-level: python3 is needed to read the command" >&2
  exit 1 # a hook error that Claude Code shows, without blocking
}

# ---- 2. The check it needs

# Whether COMMAND runs $1: at the start of a line, or after &&, ||, ; or |. Only named in text, such as
# in a commit message, it doesn't count.
runs() {
  printf '%s\n' "$COMMAND" | grep -Eq "(^|&&|\|\||;|\|)[[:space:]]*(\(+[[:space:]]*)?$1( |$)"
}

has_open_pull_request() {
  local state="${SSHC_HOOK_PR_STATE-$(gh pr view --json state --jq .state 2>/dev/null)}"
  [ "$state" = OPEN ]
}

if runs "gh pr create" || { runs "git push" && has_open_pull_request; }; then
  TASK=fullCheck
elif runs "git commit"; then
  TASK=quickCheck
else
  exit 0
fi

# ---- 3. Run it, and block the command if it fails

LOG="$ROOT/build/reports/check/$TASK.log"
mkdir -p "$(dirname "$LOG")"
if ! (cd "$ROOT" && "$GRADLE" --console=plain "$TASK") >"$LOG" 2>&1; then
  echo "Blocked: $TASK did not pass. Last 50 lines; the whole output is in $LOG" >&2
  tail -n 50 "$LOG" >&2
  exit 2
fi
exit 0
