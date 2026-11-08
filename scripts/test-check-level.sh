#!/usr/bin/env bash
# Tests of .claude/hooks/check-level.sh: which Gradle check each command gets, and that a failing one
# blocks it. No real check, commit, push or gh call runs: a stub stands in for ./gradlew, and the pull
# request state is given.
set -uo pipefail

HOOK="$(git rev-parse --show-toplevel)/.claude/hooks/check-level.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

# The stub stands in for ./gradlew: it writes down the task it got (its last argument), and fails when told to.
cat >"$WORK/gradlew" <<'STUB'
#!/usr/bin/env bash
printf '%s' "${@: -1}" >"$STUB_RECORD"
[ "$STUB_FAILS" = yes ] && exit 1
exit 0
STUB
chmod +x "$WORK/gradlew"
git init -q "$WORK/repository"

failures=0

# expect <command> <pull request state> <check fails: yes|no> <task it should run, or none> <exit code>
expect() {
  local command="$1" pr_state="$2" fails="$3" want_task="$4" want_exit="$5"
  rm -f "$WORK/record"
  # Run in a repository of its own, so the hook's logs don't overwrite the project's.
  printf '{"tool_input":{"command":"%s"}}' "$command" |
    (cd "$WORK/repository" && SSHC_HOOK_GRADLE="$WORK/gradlew" SSHC_HOOK_PR_STATE="$pr_state" \
      STUB_RECORD="$WORK/record" STUB_FAILS="$fails" "$HOOK") >/dev/null 2>&1
  local exit_code=$?
  local task
  task="$(cat "$WORK/record" 2>/dev/null || echo none)"
  if [ "$task" = "$want_task" ] && [ "$exit_code" = "$want_exit" ]; then
    echo "ok: '$command' (pull request: '${pr_state:-none}', check fails: $fails) -> $task, exit $exit_code"
  else
    echo "FAIL: '$command' (pull request: '${pr_state:-none}', check fails: $fails):" \
      "$task, exit $exit_code; expected $want_task, exit $want_exit"
    failures=$((failures + 1))
  fi
}

expect "git commit -m 'Add x'"                                  ""       no  quickCheck 0
expect "cd /tmp && git commit -m x"                             ""       no  quickCheck 0
expect "git status"                                             ""       no  none       0
expect "gh pr create --title x"                                 ""       no  fullCheck  0
expect "git push -u origin feature/x"                           ""       no  none       0
expect "git push origin feature/x"                              "OPEN"   no  fullCheck  0
expect "git push origin --delete feature/x"                     "MERGED" no  none       0
expect "git commit -m x && git push origin feature/x"           "OPEN"   no  fullCheck  0
expect "git commit -m x && gh pr create --title x"              ""       no  fullCheck  0
expect "git commit -m 'Run git push and gh pr create later'"    "OPEN"   no  quickCheck 0
expect "echo 'gh pr create' > notes.txt"                        ""       no  none       0
expect 'cd /tmp\ngit commit -m x'                               ""       no  quickCheck 0
expect 'git commit -m \"Then gh pr create\"'                    ""       no  quickCheck 0
expect "git commit -m 'Add x'"                                  ""       yes quickCheck 2
expect "gh pr create --title x"                                 ""       yes fullCheck  2
expect "git push origin feature/x"                              "OPEN"   yes fullCheck  2

if [ $failures -ne 0 ]; then
  echo "$failures hook case(s) failed"
  exit 1
fi
echo "all hook cases passed"
