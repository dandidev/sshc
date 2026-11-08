#!/usr/bin/env bash
# Claude Code PreToolUse hook: before a Bash command runs, it runs the test level the command needs.
# The levels are defined in build.gradle.kts (quickCheck, fullCheck) and run by scripts/verify.sh;
# this file only decides which one a command needs. A failed level blocks the command (exit code 2).
#
# Switches for its own tests (scripts/test-check-level.sh) only:
#   SSHC_HOOK_VERIFY    the script to run instead of scripts/verify.sh; it gets the level as its argument
#   SSHC_HOOK_PR_STATE  the pull request state to assume instead of asking gh: OPEN, MERGED, or empty

ROOT="$(git rev-parse --show-toplevel 2>/dev/null)" || exit 0
VERIFY="${SSHC_HOOK_VERIFY:-$ROOT/scripts/verify.sh}"

# ---- 1. The command about to run

# Claude Code passes the tool call as JSON on stdin.
command_about_to_run() {
  python3 -c 'import json, sys; print(json.load(sys.stdin).get("tool_input", {}).get("command", ""))'
}

# ---- 2. The level it needs
#   gh pr create                                   -> full
#   git push to a branch with an open pull request -> full
#   git commit                                     -> quick
# A command counts only where it runs: at the start of a line, or after &&, ||, ; or |. One that is
# only named in text, such as in a commit message, doesn't. A command doing several gets the highest.

# Whether the command line $1 runs the command $2.
runs() {
  printf '%s\n' "$1" | grep -Eq "(^|&&|\|\||;|\|)[[:space:]]*(\(+[[:space:]]*)?$2( |$)"
}

# The state of the pull request of the branch checked out now, or nothing if it has none.
pull_request_state() {
  if [ -n "${SSHC_HOOK_PR_STATE+set}" ]; then
    printf '%s' "$SSHC_HOOK_PR_STATE"
  else
    gh pr view --json state --jq .state 2>/dev/null
  fi
}

# The level the command line $1 needs, or nothing.
level_for() {
  if runs "$1" "gh pr create"; then
    echo full
  elif runs "$1" "git push" && [ "$(pull_request_state)" = OPEN ]; then
    echo full
  elif runs "$1" "git commit"; then
    echo quick
  fi
}

# ---- 3. Run the level, and block the command if it fails

if ! command -v python3 >/dev/null; then
  echo "check-level: python3 is needed to read the command" >&2
  exit 1 # a hook error Claude Code shows, without blocking
fi

LEVEL="$(level_for "$(command_about_to_run)")"
[ -z "$LEVEL" ] && exit 0

if ! OUT="$("$VERIFY" "$LEVEL" 2>&1)"; then
  echo "Blocked: the $LEVEL check did not pass." >&2
  printf '%s\n' "$OUT" | tail -n 50 >&2
  exit 2
fi
exit 0
