# Testing

## Groups

| Group | Runs |
|---|---|
| `allTests`, `:terminal:`, `:chat:`, `:ssh:`, `:log:allTests` | unit tests |
| `functionalTest` | the real binary over real SSH |
| `screenTest` | real terminals (tmux), `ssh -T` and `rlwrap`; needs `tmux`, `rlwrap`, `ssh`, `ssh-keygen` |
| `checkTest` | the check script and the git hooks |
| `checkLibsshBoundary` | the program uses no libssh |
| `quickCheck` | compile, unit tests, `checkTest`, `checkLibsshBoundary` |
| `fullCheck` | `quickCheck`, `functionalTest`, `screenTest` |

A group runs only if what it tests changed; force it with `--rerun-tasks`. Repeat tests with `repeatFunctionalTest`.

## Events

`scripts/check.sh <EVENT>` maps an event to a group; the whole output is in `build/reports/check/<EVENT>.log`.

| Event | Sent by | Group |
|---|---|---|
| `TASK <group>` | by hand, while working | that group |
| `COMMIT` | `pre-commit` | `quickCheck` |
| `PUSH` | `pre-push` (refuses a push to `main`) | `fullCheck` |

Once per clone: `./gradlew installGitHooks`. Never `--no-verify`.

A test that runs a program uses `TestProcess` (started from C): a `fork` in Kotlin can hang the run.

## Layers

1. **Logic:** unit tests with fakes.
2. **libssh behaviour:** `ssh/src/nativeTest/kotlin/behaviour`, a class for each libssh function the module calls and for its wrappers, against loopback. `LibSshServerRoundTest` runs the server round by round with fake sessions.
3. **Real binary:** functional and screen tests.
4. **Repetition and load:** by hand, [load-run.md](load-run.md).

## Fakes behind the APIs

The program's tests put `FakeSshServer` behind `SshApi` and a fresh `Chat` behind `ChatApi` (`Fakes.kt`). Both are internal to their modules: `build.gradle.kts` makes the program's test compilation a friend of `ssh` and `chat` (`-friend-modules`), so nothing more is public.
