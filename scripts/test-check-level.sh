#!/usr/bin/env bash
# Tests of .claude/hooks/check-level.sh: which level each command gets, and that a failing level blocks it.
# It never runs a real check, commit, push or gh call: a stub stands in for scripts/verify.sh, and the
# pull request state is given.
set -uo pipefail

ROOT="$(git rev-parse --show-toplevel)"
HOOK="$ROOT/.claude/hooks/check-level.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

# The stub writes the level it was asked for, and fails when told to.
cat >"$WORK/verify" <<'STUB'
#!/usr/bin/env bash
printf '%s' "$1" >"$STUB_RECORD"
[ "${STUB_FAILS:-no}" = "yes" ] && { echo "stub check failed"; exit 1; }
exit 0
STUB
chmod +x "$WORK/verify"

failures=0

# Runs the hook on [command] with the given pull request state, and checks the level it ran and its exit code.
expect() {
  local command="$1" pr_state="$2" fails="$3" want_level="$4" want_exit="$5"
  rm -f "$WORK/record"
  local input
  input="$(python3 -c 'import json, sys; print(json.dumps({"tool_input": {"command": sys.argv[1]}}))' "$command")"
  printf '%s' "$input" | SSHC_HOOK_VERIFY="$WORK/verify" SSHC_HOOK_PR_STATE="$pr_state" \
    STUB_RECORD="$WORK/record" STUB_FAILS="$fails" "$HOOK" >/dev/null 2>"$WORK/stderr"
  local exit_code=$?
  local level
  level="$(cat "$WORK/record" 2>/dev/null || echo none)"
  if [ "$level" != "$want_level" ] || [ "$exit_code" != "$want_exit" ]; then
    echo "FAIL: '$command' (pull request: '${pr_state:-none}', check fails: $fails):" \
      "level $level, exit $exit_code; expected level $want_level, exit $want_exit"
    failures=$((failures + 1))
  else
    echo "ok: '$command' (pull request: '${pr_state:-none}', check fails: $fails) -> $level, exit $exit_code"
  fi
}

expect "git commit -m 'Add x'"                       ""       no  quick 0
expect "git status"                                  ""       no  none  0
expect "gh pr create --title x"                      ""       no  full  0
expect "git push -u origin feature/x"                ""       no  none  0
expect "git push origin feature/x"                   "OPEN"   no  full  0
expect "git push origin --delete feature/x"          "MERGED" no  none  0
expect "git commit -m x && git push origin feature/x" "OPEN"  no  full  0
expect "git commit -m x && gh pr create --title x"   ""       no  full  0
expect "git commit -m 'Run git push and gh pr create later'" "OPEN" no quick 0
expect "cd /tmp && git commit -m x"                  ""       no  quick 0
expect "echo 'gh pr create' > notes.txt"             ""       no  none  0
expect "git commit -m 'Add x'"                       ""       yes quick 2
expect "gh pr create --title x"                      ""       yes full  2
expect "git push origin feature/x"                   "OPEN"   yes full  2

if [ $failures -ne 0 ]; then
  echo "$failures hook case(s) failed"
  exit 1
fi
echo "all hook cases passed"
