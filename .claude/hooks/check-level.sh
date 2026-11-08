#!/usr/bin/env bash
# Claude Code PreToolUse hook: runs the test level a command needs before it runs (see scripts/verify.sh).
#   gh pr create, or git push to a branch with an open pull request  -> full
#   git commit                                                       -> quick
#   anything else                                                    -> nothing
# One command that does several of these gets the highest level. Only commands that run count, not
# ones named in text, such as a commit message. If the level fails, the hook exits
# with code 2, which blocks the command and returns the error to Claude. No model is involved.
# A new level is one more rule here, a case in scripts/verify.sh and a Gradle task.
#
# For its own tests (scripts/test-check-level.sh):
#   SSHC_HOOK_VERIFY    the script to run instead of scripts/verify.sh; it gets the level as its argument
#   SSHC_HOOK_PR_STATE  the pull request state to assume instead of asking gh (OPEN, MERGED, or empty for none)

INPUT="$(cat)"

# The command about to run, read from the JSON with jq or python3; without either, the whole input.
if command -v jq >/dev/null 2>&1; then
  CMD="$(printf '%s' "$INPUT" | jq -r '.tool_input.command // empty')"
elif command -v python3 >/dev/null 2>&1; then
  CMD="$(printf '%s' "$INPUT" | python3 -c 'import json, sys; print(json.load(sys.stdin).get("tool_input", {}).get("command", ""))')"
else
  CMD="$INPUT"
fi

ROOT="$(git rev-parse --show-toplevel 2>/dev/null)" || exit 0
VERIFY="${SSHC_HOOK_VERIFY:-$ROOT/scripts/verify.sh}"

# The state of the pull request of the branch checked out now, or nothing if it has none.
pull_request_state() {
  if [ -n "${SSHC_HOOK_PR_STATE+set}" ]; then
    printf '%s' "$SSHC_HOOK_PR_STATE"
  else
    gh pr view --json state --jq .state 2>/dev/null || true
  fi
}

# Whether the command given as $1 runs as a command of its own: at the start of a line, or after
# &&, ||, ; or |. A command only named in text, such as a commit message, doesn't count.
runs() {
  printf '%s\n' "$CMD" | grep -Eq "(^|&&|\|\||;|\|)[[:space:]]*(\(+[[:space:]]*)?$1( |$)"
}

LEVEL=""
if runs "gh pr create"; then
  LEVEL="full"
elif runs "git push" && [ "$(pull_request_state)" = "OPEN" ]; then
  LEVEL="full"
elif runs "git commit"; then
  LEVEL="quick"
fi

[ -z "$LEVEL" ] && exit 0

if ! OUT="$("$VERIFY" "$LEVEL" 2>&1)"; then
  echo "Blocked: the $LEVEL check did not pass." >&2
  printf '%s\n' "$OUT" | tail -n 50 >&2
  exit 2
fi
exit 0
