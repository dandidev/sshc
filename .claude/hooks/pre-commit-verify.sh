#!/usr/bin/env bash
# Claude Code PreToolUse hook: when Claude is about to run 'git commit', scripts/verify.sh runs first.
# If the check fails, the hook exits with code 2, which blocks the commit and returns the error to Claude.
# No model is involved: running it uses no usage; only the returned error text enters the context.

INPUT="$(cat)"

# Extract the command about to run (with jq if available, otherwise plain text matching).
if command -v jq >/dev/null 2>&1; then
  CMD="$(printf '%s' "$INPUT" | jq -r '.tool_input.command // empty')"
else
  CMD="$INPUT"
fi

case "$CMD" in
  *"git commit"*)
    ROOT="$(git rev-parse --show-toplevel)"
    if ! OUT="$("$ROOT/scripts/verify.sh" 2>&1)"; then
      echo "Commit blocked: verify.sh did not pass." >&2
      printf '%s\n' "$OUT" | tail -n 50 >&2
      exit 2
    fi
    ;;
esac
exit 0
