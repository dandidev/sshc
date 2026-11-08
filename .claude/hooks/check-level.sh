#!/usr/bin/env bash
# Claude Code PreToolUse hook: runs the test level a command needs before it runs (see scripts/verify.sh).
#   gh pr create, or git push to a branch with an open pull request  -> full
#   git commit                                                       -> quick
#   anything else                                                    -> nothing
# One command that does several of these gets the highest level. If the level fails, the hook exits
# with code 2, which blocks the command and returns the error to Claude. No model is involved.
# A new level is one more rule here, a case in scripts/verify.sh and a Gradle task.
#
# For its own tests (scripts/test-check-level.sh):
#   SSHC_HOOK_VERIFY    the script to run instead of scripts/verify.sh; it gets the level as its argument
#   SSHC_HOOK_PR_STATE  the pull request state to assume instead of asking gh (OPEN, MERGED, or empty for none)

INPUT="$(cat)"

# The command about to run (with jq if available, otherwise the whole input as plain text).
if command -v jq >/dev/null 2>&1; then
  CMD="$(printf '%s' "$INPUT" | jq -r '.tool_input.command // empty')"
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

LEVEL=""
case "$CMD" in
  *"gh pr create"*) LEVEL="full" ;;
esac
if [ -z "$LEVEL" ]; then
  case "$CMD" in
    *"git push"*) [ "$(pull_request_state)" = "OPEN" ] && LEVEL="full" ;;
  esac
fi
if [ -z "$LEVEL" ]; then
  case "$CMD" in
    *"git commit"*) LEVEL="quick" ;;
  esac
fi

[ -z "$LEVEL" ] && exit 0

if ! OUT="$("$VERIFY" "$LEVEL" 2>&1)"; then
  echo "Blocked: the $LEVEL check did not pass." >&2
  printf '%s\n' "$OUT" | tail -n 50 >&2
  exit 2
fi
exit 0
