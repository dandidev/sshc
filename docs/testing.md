# Testing

How the tests are grouped, when each group runs, and what to do when one fails. What each test layer covers is under "Test layers" below; how users see the server is in [commands.md](commands.md).

## Three parts, each with one job

| Part | Its one job | Where |
|---|---|---|
| Gradle | Defines the tests and the test groups | `build.gradle.kts` |
| The event script | Runs the group an event needs, prints a short result, keeps the whole output | `scripts/check.sh <EVENT>` |
| The senders | Decide when an event comes | `.githooks/pre-commit`, `.githooks/pre-push`, and Claude |

Neither part knows the others' job: Gradle doesn't know when it runs, the script doesn't know when an event comes, and the senders don't know what runs.

## Test groups

| Group | What it runs |
|---|---|
| `allTests` | the unit tests of the root project, which test the program (the reactor, connections, the server events) and its test tools; `:terminal:allTests` those of the module `terminal`, `:chat:allTests` those of the module `chat`, `:ssh:allTests` those of the module `ssh`, `:log:allTests` those of the module `log` |
| `functionalTest` | the tests against the real server binary, over real SSH |
| `screenTest` | typing situations in real terminals (tmux), with `ssh -T` and with `rlwrap`; needs `tmux`, `rlwrap`, `ssh` and `ssh-keygen` |
| `checkTest` | `scripts/test-check.sh`: the event script and the git hooks |
| `checkLibsshBoundary` | fails if the main code of the root project uses libssh, which only the module `ssh` may call; `chat` doesn't depend on `ssh`, so it can't |
| `quickCheck` | compile, `allTests`, `:terminal:allTests`, `:chat:allTests`, `:ssh:allTests`, `:log:allTests`, `checkTest`, `checkLibsshBoundary` |
| `fullCheck` | compile, `allTests`, `:terminal:allTests`, `:chat:allTests`, `:ssh:allTests`, `:log:allTests`, `checkTest`, `checkLibsshBoundary`, `functionalTest`, `screenTest` |

**A group runs only when what it tests has changed.** Gradle compares a group's inputs with those of the last run that passed, and skips it (`UP-TO-DATE`) if they are the same. The inputs are:
- for `functionalTest` and `screenTest`, the test binary and the server binary;
- for `checkTest`, the script and the hooks.

`checkLibsshBoundary` has no mark to compare with, so it reads the sources every time; that takes a moment.

A change in a document, or in code that doesn't change a binary, such as a comment, runs no tests. To run them anyway, use `--rerun-tasks`, or `repeatFunctionalTest` to repeat them.

## Events

| Event | Sent by | When | Group |
|---|---|---|---|
| `TASK <group>` | Claude | after each step of a task | that task's own group, e.g. `scripts/check.sh TASK screenTest` |
| `COMMIT` | `.githooks/pre-commit` | before every commit | `quickCheck` |
| `PUSH` | `.githooks/pre-push` | before every push, except one that only deletes branches; a push to `main` is refused instead | `fullCheck` |
| `RELEASE` | Claude, after the owner agrees | before a version | not defined yet: what layer 4 needs is task 4 in [progress.md](progress.md) |

There is no event after a merge into `main`. The push before the pull request already ran `fullCheck` on the same code, since a branch is rebased on the latest `main` before its pull request.

## Push rules

| Rule | What happens |
|---|---|
| A task branch is pushed without asking | `PUSH`: `fullCheck` runs first; with no code change since the last pass, it takes seconds |
| After a rebase, a task branch may be pushed with `--force-with-lease`, nothing else forced | `PUSH`, as above |
| A merged branch is deleted on `origin` when cleaning up | no event: the hook sees that every ref pushed is a deletion |
| `main` changes only through a pull request: no push, force-push or deletion | `.githooks/pre-push` refuses any push that changes `main`, with a message. GitHub doesn't protect it (a private repository on the free plan), so the hook does. |
| A version tag is pushed only after asking | `PUSH`; the checks a version needs come with `RELEASE` |

## The git hooks

The hooks that send `COMMIT` and `PUSH` are git's own: git runs `pre-commit` before every commit and `pre-push` before every push, whoever starts them, a person in a terminal or Claude.

| What | In the remote repository? |
|---|---|
| The hook scripts in `.githooks/` | **Yes:** files like any other, so every clone has them. |
| The setting that makes git use them (`core.hooksPath = .githooks`) | **No:** it is local to each clone, in `.git/config`. |
| Git's default hook directory, `.git/hooks/` | **No:** it never leaves the clone; we don't use it. |

Git keeps the setting out of the repository on purpose: if a clone could turn on its own hooks, downloading a repository could run any code on your machine. So each clone turns them on once:

```
./gradlew installGitHooks
```

The task runs `git config core.hooksPath .githooks`. To check it: `git config --get core.hooksPath` prints `.githooks`. To turn them off again: `git config --unset core.hooksPath`.

A hook's output is part of the git command's output: `==> PUSH: fullCheck` and then `OK`, or the failure with the path of the log. If a check fails, git stops the commit or the push. So whoever runs the command sees what ran and how it ended, and decides what to do next.

## Setting up and using it

- **Once per clone:** `./gradlew installGitHooks`, see above.
- **Never `--no-verify`:** it skips the hooks, and with them the checks.
- **When a check fails,** the commit or push stops. Its output names the event, the group and the last lines, and the whole Gradle output is in `build/reports/check/<EVENT>.log`. Fix the cause, and don't work around the check.
- **By hand,** any event can be sent to see in advance what it would do: `scripts/check.sh PUSH`.

## Adding to it

- **A new test group** is a Gradle task in `build.gradle.kts`. If it runs a test binary, it declares its inputs and calls `runOnlyWhenInputsChange()`.
- **A new event** is one line in the table of `scripts/check.sh`, a case in `scripts/test-check.sh`, and a row in the table above.
- **A new sender** sends an existing event: for example a CI job that runs `scripts/check.sh PUSH`.
- **A test that runs a program** uses `TestProcess`, which starts it from C (`spawn.def`) and never with a `fork` in Kotlin: on its way back to Kotlin the new process could join a garbage collection that was under way and wait for threads only the test has. It then never ran the program, and Gradle waited for it with no limit. `TestProcessTest` reproduces it.

## Why it works this way

How we got here, so that a later change can build on the reasons and not only on the result.

- **The problem:** every commit ran every test, for minutes, even for a change to a document. A rare timing fault in one screen test then blocked even that.
- **Two levels:** a quick check before a commit, and the full one before the code goes to others. A fast loop while working, and a full gate before integrating, is how projects usually do it. Where there is CI, the gate runs there; this project has none yet.
- **Tests by event, in three parts:** first we wrapped Gradle in a script with a step runner of its own, and guessed from the text of each command whether it was a commit or a push. Both were too complicated to read, and the levels were written down in three places. The design now gives each part one job: Gradle defines the groups, `check.sh` maps an event to a group, and the senders decide when. A new event or group touches one place.
- **Git's hooks as senders:** git already knows when a commit or a push happens, so nothing has to guess it. The hooks run for a person and for Claude alike, and their output reaches whoever ran the command. `pre-push` also refuses a push to `main`, since GitHub doesn't protect it. They need turning on once per clone (see above). The other option was a Claude Code hook: it only sees Claude's commands, and has to recognize them from text.
- **No event after a merge:** the push before a pull request already ran `fullCheck` on the same code, so running it again after the merge proves nothing new. A full run with more behind it comes with `RELEASE`, before a version.
- **Run only what changed:** a push should test only when the code changed. Gradle already decides this for every task from its inputs, so the test groups only declare theirs. No condition in the hooks or the script.
- **Rejected:** several agents running groups in parallel, since Gradle builds one at a time per project, and the timing-dependent tests would get less stable; choosing tests from the changed files, which is too much for a project this size; running only when a pull request is open, which Gradle's own check replaced.

## Open for later (proposals, not decided)
- **`RELEASE`:** `fullCheck` repeated, and the load run with pass criteria (task 4).
- **CI:** it would send `PUSH` for every pull request, with the same script, and so cover what local hooks can't, such as a forgotten `installGitHooks`.
- **Running groups in parallel,** once the timing-dependent tests are stable (task 1).

## Test layers
Tests build on each other, so the layer that fails shows where to look:
1. **Logic:** `Chat`, `Room`, `Terminal`, `LineReader`, `Visit`, filters. Runs in milliseconds, always.
2. **libssh behaviour:** what the design relies on, such as "writing can run the poll". Runs always.
3. **Real binary:** the functional tests, which check the bytes the server sends, and the screen tests (`screen/ScreenTest`), which check what a user sees once a terminal, its line editing or `rlwrap` have handled them. Run before every commit.
4. **Repetition and load:** layer 3 many times and under heavy traffic. Runs before a version. The load run and the matrix of the two reactor timings (`scripts/load.sh`, `scripts/load-matrix.sh`) are described in [load-run.md](load-run.md).

Layer 2 has the tests of `ssh/src/nativeTest/kotlin/behaviour`: a class for each libssh function the module `ssh` calls (`Ssh<Function>Test`, 47 of them, grouped in the steps of the work as bind, session, message, key, event and channel), with a case for each thing the program relies on, against a loopback server and a raw libssh client; there is no function that another test is trusted to cover, since that test may change. `ssh_callbacks_init` has none, as it is a C macro that the program does not call: `ChannelCallbackRecorder` fills the size in by hand as `LibSshChannel` does, and one case shows that libssh ignores a struct without it. The helpers (`LoopbackServer`, `RawClient`, `ManualLogin`, `LoggedInRoom`, `TcpProbe`, `SocketPair`, `BareBind`) keep what a test needs to set up apart from what it measures. `SshEventChurnTest` is a scenario of its own, not a function. Also in layer 2: the load generator's own client assumptions, and `SshAcceptorTest` in the module `ssh`, which reads the five socket options that notice a vanished peer from a real accepted connection with `getsockopt`. `PollerTest` and `LibSshServerTest` test the shared wait and the server that joins the listener, the watcher and the logins (`RunningServer` builds it, with a clock that stands still), and `LibSshSessionTest` and `LibSshChannelTest` test the two wrappers against a real loopback connection (`WrappedSession` builds it): what they make of libssh's results, that is the three ends of the key exchange, each request as a plain value, what a send returns, what reaches the listener, and the write that fails a session when another one's end was not read first. Layer 4 has only the load run (`scripts/load.sh`), which no check runs. `quickCheck` runs layer 1; `fullCheck` runs layers 1 and 3.
