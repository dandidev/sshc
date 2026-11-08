#!/usr/bin/env bash
# Tests of scripts/check.sh and the git hooks that send it events: which Gradle group each event runs,
# that a failed group fails, and when the hooks send nothing. A stub stands in for ./gradlew, so no
# real test runs.
set -uo pipefail

ROOT="$(git rev-parse --show-toplevel)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

# The stub writes down the group it got (its last argument), and fails when told to.
cat >"$WORK/gradlew" <<'STUB'
#!/usr/bin/env bash
printf '%s' "${@: -1}" >"$STUB_RECORD"
[ "$STUB_FAILS" = yes ] && exit 1
exit 0
STUB
chmod +x "$WORK/gradlew"
git init -q "$WORK/repository" # where the runs keep their logs, apart from the project's

failures=0

# expect <description> <stdin> <group failing: yes|no> <group it should run, or none> <exit code> <command...>
expect() {
  local description="$1" input="$2" fails="$3" want_group="$4" want_exit="$5"
  shift 5
  rm -f "$WORK/record"
  printf '%s' "$input" | (cd "$WORK/repository" && SSHC_CHECK_GRADLE="$WORK/gradlew" STUB_RECORD="$WORK/record" \
    STUB_FAILS="$fails" "$@") >/dev/null 2>&1
  local exit_code=$?
  local group
  group="$(cat "$WORK/record" 2>/dev/null || echo none)"
  if [ "$group" = "$want_group" ] && [ "$exit_code" = "$want_exit" ]; then
    echo "ok: $description -> $group, exit $exit_code"
  else
    echo "FAIL: $description: $group, exit $exit_code; expected $want_group, exit $want_exit"
    failures=$((failures + 1))
  fi
}

CHECK="$ROOT/scripts/check.sh"
ZERO="0000000000000000000000000000000000000000"
SOME="1111111111111111111111111111111111111111"

# The event table
expect "COMMIT"                 "" no  quickCheck 0 "$CHECK" COMMIT
expect "PUSH"                   "" no  fullCheck  0 "$CHECK" PUSH
expect "TASK screenTest"        "" no  screenTest 0 "$CHECK" TASK screenTest
expect "TASK without a group"   "" no  none       1 "$CHECK" TASK
expect "an unknown event"       "" no  none       2 "$CHECK" MERGE
expect "no event"               "" no  none       2 "$CHECK"
expect "COMMIT, group fails"    "" yes quickCheck 1 "$CHECK" COMMIT
expect "PUSH, group fails"      "" yes fullCheck  1 "$CHECK" PUSH

# The senders
expect "pre-commit"                    "" no quickCheck 0 "$ROOT/.githooks/pre-commit"
expect "pre-push of a branch"          "refs/heads/x $SOME refs/heads/x $ZERO
" no fullCheck 0 "$ROOT/.githooks/pre-push"
expect "pre-push deleting a branch"    "(delete) $ZERO refs/heads/x $SOME
" no none 0 "$ROOT/.githooks/pre-push"
expect "pre-push, group fails"         "refs/heads/x $SOME refs/heads/x $ZERO
" yes fullCheck 1 "$ROOT/.githooks/pre-push"
expect "pre-push to main"              "refs/heads/main $SOME refs/heads/main $SOME
" no none 1 "$ROOT/.githooks/pre-push"
expect "pre-push of a branch to main"  "refs/heads/x $SOME refs/heads/main $SOME
" no none 1 "$ROOT/.githooks/pre-push"
expect "pre-push deleting main"        "(delete) $ZERO refs/heads/main $SOME
" no none 1 "$ROOT/.githooks/pre-push"
expect "pre-push of a branch and main" "refs/heads/x $SOME refs/heads/x $ZERO
refs/heads/main $SOME refs/heads/main $SOME
" no none 1 "$ROOT/.githooks/pre-push"

if [ $failures -ne 0 ]; then
  echo "$failures case(s) failed"
  exit 1
fi
echo "all cases passed"
