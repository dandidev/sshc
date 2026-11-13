# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

# SSH Chat – Kotlin/Native (cinterop)

SSH-based chat application built with Kotlin/Native, using a native library through cinterop.
Three Gradle modules and the program, each with one target, `linuxX64("native")`: `chat`, everything chat (its users, room and commands), in `chat/src/...`; `terminal`, one person's screen and keyboard (lines in, text shown above the typed line), in `terminal/src/...`; `ssh`, everything SSH, starting with the Kotlin binding of libssh, in `ssh/src/...`; and the root project, the program that joins them (the event loop, the sessions, the protections, `Main`, `ShutdownSignal`, and the functional, screen and load tests of the binary), in `src/nativeMain` and `src/nativeTest`. The modules are cut by what they know, not by technology. libssh is bound through `ssh/src/nativeInterop/cinterop/libssh.def` and must be installed on the system. It is meant to run as a public server: treat every client as hostile.

## Architecture
- Layers: UI / CLI → domain (chat logic) → SSH adapter → cinterop bindings. Dependencies point inwards only.
- All code lives in `nativeMain`; add `commonMain` only when a second target exists.
- Layers in the code:
  - The module `chat`, package `io.github.dandidev.sshc.chat`: the chat, without libssh or terminals. Its contract, how to use it and what it hides: `chat/README.md`. `Chat` lets people in as a `User`, one object per person that the room holds too, and owns the rules for the whole chat (`NickPolicy`, nick and color); `CommandParser` turns a line into a `Command`; everything a user sees is a `ChatEvent`. Inside, in `internal`: `Room`, who is in it and who gets what. It uses the module `terminal` only for `DisplayText`. All of it is unit tested without sockets.
  - The module `terminal`, package `io.github.dandidev.sshc.terminal`: one person's screen and keyboard, knowing nothing about the chat or SSH. Its contract and what it hides: `terminal/README.md`. `Terminal` makes lines out of bytes, handles `/width` and `/rlwrap`, writes the prompt, and shows `StyledText` above the typed line or the rlwrap way; `DisplayText` is the one rule for what may reach a terminal or the log.
  - The root project, package `io.github.dandidev.sshc`: the program. `EventLoop` (the loop: it only decides when), `Sessions` (a visit begins: a client becomes a user with a session, or is refused for its name; it ends: logged if a rule was broken, and closed), `ClientSession` (one visit over one connection: the client, its terminal and its user, and when and why it ends), `ChatView` (the words and colors of each event, and the notices), `FloodGuard` (the one message limit, counted per session or per key, as `FloodCounting` says), `ServerEvents` (the program's side of the SSH server: the login's log lines), with `RateLimit`, `DropReason` and `LogQueue`. They see SSH only through the `ssh` module's contract, so they are unit tested with fakes (`FakeSshServer`, `FakeSshClient`).
  - The module `ssh`, package `io.github.dandidev.sshc.ssh`: everything SSH, and the only module that sees libssh. It runs the logins and hands over clients that have logged in. Its contract, how to use it and what it hides: `ssh/README.md`. Inside, in `internal`: `Logins` runs the logins in progress, each a `Login` (state machine) over an `SshSession` (with `SshRequest` and `KeyExchangeStatus`), and hands each finished one over as a `LoggedInClient`, which keeps its input (`Inbox`) and the output its window has no room for (`OutputQueue`) and takes a quit through its steps; all unit tested with fakes; `LibSshServer` owns `SshListener` (the `ssh_bind`) and `ActivityWatcher` (the `ssh_event`), `LibSshSession` the `ssh_session`, `LibSshChannel` the `ssh_channel`; each frees what it owns, in order.
  - The root project's package `native`: `ShutdownSignal`, the signal pipe with its own C code (`shutdownsignal.def`). How a connection calls libssh, and what wakes the reactor, step by step: `docs/architecture.md`.
- Threads: `reactor` owns all libssh handles and all chat state, so these need no locks. `log` exists only because stdout can block. `main` starts them and runs the shutdown sequence: reactor, server (its logins in progress, its event and bind), log.
- libssh behaviour that the design depends on:
  - A session still logging in stays out of the shared `ssh_event`: `ssh_message_get` polls that context and would blame this session for another session's socket error. The `ssh_event` only watches its fd, until `LoggedInClient.start` has read what was waiting and joins it.
  - `ssh_set_blocking(session, 0)` doesn't make the socket non-blocking, so `SshListener` also sets `O_NONBLOCK`. Otherwise one client that stops reading can halt the reactor in `send`.
  - At the end of the login `Login` has the session discard every other SSH request (`SshSession.discardRequests`, a message callback), without a reply: libssh would otherwise keep them all, and one client could grow the server's memory without limit. So a client asking for a second session gets no answer.
  - `ssh_channel_write` accepts only what fits the client's window; `LoggedInClient` keeps the rest and retries at each `SshClient.send`.
  - `ssh_channel_write` runs libssh's poll, which can call back into `onData`. So output is only queued while handling input, and sent from `ClientSession.sendOutput`, outside the poll.
  - libssh can report the end of a client's input while it hands over bytes it already holds, so `LoggedInClient.takeInput` puts the end after all the bytes taken with it.
- A reactor round serves input, then events, and only for connections that signalled, through `SshClient.listen` or the chat's `onEvents`: libssh callbacks only store and signal. Input comes first so that a reply or a departure notice goes out in the same round. What gives no signal (dropped sockets, deadlines, output that had no room) is checked by `doHousekeeping` every 500 ms.
- The server refuses every pty request. That keeps the client's terminal in line mode: it edits and echoes locally, and sends a whole line on Enter, so the server isn't woken for every key. OpenSSH prints `PTY allocation request failed` unless run with `-T`.
- `Terminal` writes a prompt after the welcome and after each Enter, the only moments the server knows the client's line is empty. Later messages go above the line being typed, which moves down with the cursor (`insertAboveTypedLine`): the client's terminal holds that line, so the server must not clear or redraw it. Messages are wrapped to the user's width, 80 columns or what `/width` set, so each row is inserted. A typed text longer than one row still breaks this: Ctrl-R redraws it. `/rlwrap on` switches a user to the old output (clear the line, the messages, a new prompt), which is right with `rlwrap`: it holds the typed line and redraws it.
- The signal handler is in C (`shutdownsignal.def`) and only writes a byte to the `ShutdownSignal` pipe. Never write one in Kotlin, however small: a `staticCFunction` enters the Kotlin runtime on whichever thread the kernel picks, and on a thread that is still starting that crashes the server.

## Commands
- Tests run by event: Gradle defines the groups, `scripts/check.sh <EVENT>` runs the group an event needs, and the git hooks (`COMMIT`, `PUSH`) and I (`TASK <group>` after each step of a task) send the events. A group runs only when what it tests has changed. The groups, the events, the push rules and how to extend it: `docs/testing.md`.
  - Turn the git hooks on once per clone: `./gradlew installGitHooks`.
  - Never use `--no-verify`: it skips the hooks, and with them the checks.
- Unit tests only: `./gradlew allTests :terminal:allTests :chat:allTests :ssh:allTests`
- One test class: `./gradlew :chat:nativeTest --tests 'io.github.dandidev.sshc.chat.internal.RoomTest'`
- Build the debug binary: `./gradlew linkDebugExecutableNative` (output in `build/bin/native/debugExecutable/sshc.kexe`)
- Run: `sshc.kexe [port] [hostkey-file] [max-connections]`, by default port 2222, `./hostkey` and 256 connections. Create a host key with `ssh-keygen -t ed25519 -N '' -f hostkey`. Clients must log in with a public key.
- Functional tests against the real binary: `./gradlew functionalTest` (`allTests` leaves them out).
- Screen tests: `./gradlew screenTest` plays typing situations in real terminals (tmux), with `ssh -T` and with `rlwrap -A ssh -T` and `/rlwrap on`, and checks each user's whole screen and cursor. Repeat them with `repeatFunctionalTest '-Pfilter=*ScreenTest*'`. A failure prints the expected and the actual screen side by side.
- Repeat functional tests: `./gradlew repeatFunctionalTest -Pruns=5 '-Pfilter=*ChatFunctionalTest*'` prints only a summary, and failed runs' logs stay in `build/reports/repeatFunctionalTest`. By default it runs all of them 10 times. To keep usage low, let the `test-runner` agent (Haiku) run it, and repeat only what changed.
- Load run on this machine: `./scripts/load.sh [--users 20] [--duration 20m] [--join-window 2m] [--min-gap 1s] [--max-gap 5s] [--seed 1]` starts a release server and a room of chatting bots, prints a live line each second and the command to join from another terminal. At the end or on Ctrl-C the bots leave, the server stops, and `build/reports/load/<time>/report.html` shows the run in charts. The exit code is 0 only for a clean run. How to run and read it, and the saved results: `docs/load-run.md`.
- If a check fails: stop, report which task failed and why. Do not try to work around it.

## Way of working
- **Every task starts with an agreement in three parts,** and work begins only after my yes:
  - **What we do:** one sentence.
  - **In:** a list. It always names what the change touches besides the code: the tests, and the documents of the Definition of done, each to update or new, or one sentence on why none.
  - **Out:** a list.
- **During the task,** speak up only when something doesn't fit "In", with one short question: into this task, a new task, or leave it. A new task is written down only after my yes.
- **At the end,** a short report: what was done and what is left open, with no new proposals. Before it, the Definition of done is checked on the task's branch, so that everything the task touches is done there.
- **One topic per message.**
- New functionality that needs classes that don't exist yet: **discuss it with me first**. The plan contains:
  - the package and where it sits in the layers,
  - each class with a one-line responsibility and how it is modelled (interface, sealed type, data class, regular class),
  - the simplest alternative you considered, and why you chose what you chose,
  - the test plan (unit and, if user-visible, functional).
  - **open for later:** what the plan leaves out on purpose and could grow into, with my proposals, so that new insights have a place. They are proposals, not tasks.
  Implement only after I approve it.
- If a request is ambiguous, ask instead of guessing.
- A proposal is not a task: do only what I have decided, and never add a new item on your own.
- Ask one question at a time, unless the questions belong together.
- Work in small, self-contained steps; the code must compile at the end of every step.
- Stay in scope: don't refactor or reformat unrelated code. If you notice something worth improving, mention it instead.
- Don't add new dependencies (Gradle libraries, native libraries) without asking.

## Design principles
- **Thread ownership:** every piece of mutable state has one owning thread; only immutable data or a thread-safe queue crosses threads.
- **libssh callbacks only store and signal:** never write from a callback, and never run chat logic in one.
- **A new thread only for something that blocks:** everything else runs on the reactor.
- **Every queue has a limit and an overflow rule,** unless another limit provably bounds it.
- **Optimize only after measuring:** no per-round budgets, subscriptions or the like in advance.
- **Simple means simple for a person, not small.** This holds for the whole project: code, tests, scripts, build files and documents. A design is simple when a person can understand it and change it without strain, and the principles here are how we get there. Few classes or few lines aren't the goal: a well-named small class is simpler than a dense function.
  - **One responsibility, said by its name:** each class, function, file or task does one thing, and its name tells what. Reading the name is enough to know whether a change belongs there.
  - **A change has one obvious place:** to change a behaviour, a person finds the one part that owns it, without reading the rest.
  - **Extending means adding:** a new case (a command, a check, a client kind) is a new part or a new entry, not edits spread over many parts.
  - **Use the structure the tool gives, and define each thing once:** what Gradle, Kotlin, git or `gh` already structure (test groups, tasks, branches) is used as it is, not rebuilt around it with scripts of my own. Nothing is written down twice.
  - **The flow reads top-down,** with the steps named, not hidden in clever expressions.
  - **The complexity is the problem's, not the solution's:** no tricks, no generality "just in case", and no shortcut that makes the next change harder.
- **KISS comes first:** the simplest solution that solves today's task. No speculative abstractions, no interface with a single implementation unless it is needed for testing or for the native boundary.
- **KISS is the default, not a reason for silence:** if a more complex solution is professionally better, a task should be broken down further, or something is technically incomplete, raise it with the options. Raising it isn't doing it: I decide.
- **SOLID**, applied pragmatically: one reason to change per class; if a class grows a second responsibility, flag it and propose a split.
- **Object-oriented design the Kotlin way** (from the official Kotlin docs):
  - Composition over inheritance. Classes stay final; use `open` only for a class deliberately designed for extension. Reuse behaviour through interfaces and delegation (`by`), not base classes.
  - Interfaces define contracts and carry no state; an abstract class only when subclasses really share state.
  - Closed sets of variants (connection states, protocol messages, errors) are `sealed` types handled with exhaustive `when`; plain constant sets are `enum class`; values are immutable `data class`es.
  - Dependencies come in through the constructor, so they can be faked in tests. No singletons holding mutable global state.
  - Narrowest visibility that works: `private` → `internal` → `public` only for real module API. Expose read-only views of mutable state.
  - Classic design patterns only where they solve a real problem; many (Strategy, Decorator, Singleton, Visitor) map to a lambda, delegation, an `object` or a sealed `when` in Kotlin — prefer that lighter form.
- Isolate native (cinterop) calls in a thin adapter layer that owns native memory and translates C errors into domain types; domain code never sees the generated bindings.
- **A module shows a contract, and hides the rest.** The contract is what it declares `public`, and `explicitApi()` in its build file makes every declaration say whether it belongs to it. The files of the contract sit at the root of the module's package; everything else goes into its `internal` package. The module's `README.md` describes the contract: what it offers, how to use it, what it hides, and from which thread. The root project is the program, so it has no contract.
- **Each piece of knowledge has one home.** Data and decisions go where they belong first. Only when a module needs a decision that truly belongs to the program does its contract say so, with a callback or an interface the program implements (as `tryTakeMessage` and `SshServerEvents`). A callback never fetches back what was put in the wrong place.
- Only the module `ssh` uses libssh; `checkLibsshBoundary` fails the build if the main code of the root project does, and `chat` can't, as it doesn't depend on `ssh`. A new libssh call goes into `ssh`, behind `SshServer`, `SshClient` or a new part of its contract.
- A name says what the code actually does: a function that only queues isn't `write`, and one with a side effect doesn't read like a question.
- Constants: no magic numbers or strings inline. Keep each in the narrowest scope that uses it (file-level `private const val` or `companion object`; a feature-level `object` only when several files share it), named in SCREAMING_SNAKE_CASE.

## Vocabulary
Use one word per concept, in code, comments and documents. Generated libssh names stay as they are.

| Concept | Word | Avoid |
|---|---|---|
| The program on the other end of SSH | `client` | `peer`, `source` (`peer` is fine for the TCP peer, `source` for the general `PerSourceLimiter`) |
| The person in the chat | `user` | `member`, `client` |
| One established SSH connection | `connection` | `conn` |
| The libssh object | `session` in `ssh` | any other meaning; `ClientSession`, one visit over one connection in the program, is the one exception |
| The whole login: key exchange, auth, channel and shell | `login` | `auth` |
| The authentication step of a login | `auth` | `login` |
| Entering the room | `join` | `start`, `enter` |
| The server throwing a client out for breaking a rule | `drop` | `kick`, `refuse` |
| Denying one request, while the connection stays | `refuse` | `drop` |
| Freeing native resources | `close` | `abandon`, `release` |
| The user asking to go | `quit` | `exit` |
| Removing the user from the room | `leave` | `quit` |
| The client's EOF | `inputEnd` | `finishedSending`, `endOfInput` |
| Only putting something in a queue | `enqueue` | `write`, `send` |
| Really sending it to the client | `send` | `write`, `flush` (the private step of sending is an exception) |
| Giving an event to a user | `post` | `send` |
| Taking everything out of a store | `takeAll` | `takePending` |
| A chat message | `message` | `msg` |
| A libssh message | `sshMessage` | `msg` |
| A line the client typed | `line` | `input` |
| Raw received data | `bytes` | `data`; `chunk` only in `Utf8Decoder`, where it means a piece |
| What identifies a key | `fingerprint` | `id` |
| The name shown in the chat | `nick` | `name` |
| The SSH user name | `username` | `user`, `rawName` |
| Monotonic time | `clock()`, `now: Duration` | wall clock time under these names |
| Size limits and buffers in bytes | `*_BYTES` | `*_SIZE` |

The general Kotlin naming patterns are in `.claude/rules/kotlin.md`. This project adds:
- **`try`:** a function with a side effect whose Boolean result says whether it succeeded, as in `tryTake`, `tryPut` and `tryConsumeRequest`.
- **`should`:** allowed besides `is` and `has` for a decision already made, as in `shouldClose`.
- **Waiting in tests:** `await*` waits for an event, and `waitFor*` for a fixed time, which only `waitForRampUp` does.
- **Test names:** in backticks, as a sentence.

## Security
- Never log passwords, private keys, passphrases or session secrets, not even at debug level.
- Never hardcode credentials; never disable host key verification, not even "temporarily".

## Documentation in code
- The first sentence of every KDoc (`/** ... */`) is a summary on its own, as the IDE and generated docs show it alone; never a bare fragment such as "Oldest first.".
- **Class, interface, object, enum:** a noun phrase ("The logins in progress, ..."), then why it exists if that isn't obvious, then its thread ("Reactor thread only."). Never "It exists..." or "This class...".
- **Non-private function:** one sentence, a third-person verb phrase that says what it does ("Returns ...", "Sends ...", "Closes ..."), extended with what the name and signature don't say. Never "This method ...".
- **Property and value:** a noun phrase; a Boolean starts with "Whether ...". A `try*` function says "...; returns false if ...", a nullable result "..., or null if ...".
- No `@param` or `@return`: link a parameter with `[name]` inside the sentence (Kotlin coding conventions).
- A private function, or a property whose name says it all, gets a KDoc only when its name isn't enough; an `override` gets none, as it inherits its interface's.
- Don't restate the code. A `//` comment only for a reason the code can't show, such as libssh behaviour.
- Everything that goes into the repository is in English: code, comments, commit messages and documents.

## Tests
- Every new class with behaviour comes with unit tests (`kotlin.test`), testing through its public API with the native layer replaced by fakes. Pure data holders don't need their own tests.
- Bug fix: first write a test that reproduces the bug and fails, then fix it.
- Never delete, skip or weaken an existing test to make the build pass. If you think a test is wrong, tell me why.
- User-level behaviour (e.g. two clients connect, a message arrives) is covered by functional tests using a real SSH connection against a local server started in the test.
- Never use a fixed `sleep` for timing; wait for an event with a timeout. The one exception is `TestServer.waitForRampUp`, for tests that have no event to wait for after startup.
- Check that a new test can fail: break the code on purpose once and see it catch the bug. It must fail for the reason the test is about: read the failure message, not just the result.
- Run the code's tests through Gradle tasks. For something no test covers yet, an ad-hoc check is allowed without asking if it only reads, or only uses processes you started yourself; otherwise ask first. Mention it in the report, and if it shows a bug or a behaviour worth keeping, turn it into a real test.
- Run a new or changed functional test 10 times before accepting it: a test that passes once proves little. If even one run fails, don't commit: find out why first.
- A test must prove it reached the state it's about, otherwise it passes for the wrong reason.
- After a crash, look at the evidence first, the server's output or the core dump, and only then form a theory.
- Stop only processes you started yourself. Never kill by name.
- Every assumption about libssh's behaviour gets its own test that pins down that one behaviour.
- A bug's cause is stated only with evidence, such as a failing test, a stack trace or a trace of the run. Until then it's a hypothesis, and has to be called one.

### Test layers
Tests build on each other, so the layer that fails shows where to look:
1. **Logic:** `Chat`, `Room`, `Terminal`, `LineReader`, `ClientSession`, filters. Runs in milliseconds, always.
2. **libssh behaviour:** what the design relies on, such as "writing can run the poll". Runs always.
3. **Real binary:** the functional tests, which check the bytes the server sends, and the screen tests (`screen/ScreenTest`), which check what a user sees once a terminal, its line editing or `rlwrap` have handled them. Run before every commit.
4. **Repetition and load:** layer 3 many times and under heavy traffic. Runs before a version.

Layer 2 doesn't exist yet apart from the load generator's own client assumptions, and layer 4 has only the load run (`scripts/load.sh`), which no check runs. `quickCheck` runs layer 1; `fullCheck` runs layers 1 and 3.

## Definition of done
A task is finished only when every item of this checklist holds; the pull request description repeats it, ticked:
- [ ] on its own branch, off the latest `main`;
- [ ] tests for the change, each seen failing for the right reason by breaking the code on purpose;
- [ ] a screen test when what a user sees in a terminal changes;
- [ ] docs for a feature (`docs/commands.md` or the document it concerns), or one sentence on why none are needed;
- [ ] `docs/how-it-works.md` still tells the truth: a change that alters one of its stories updates it;
- [ ] `docs/progress.md` updated;
- [ ] new classes have KDoc and tests, and no unexplained `TODO` is left behind;
- [ ] `./gradlew fullCheck` passed;
- [ ] the report below is written.

## Git
- `main` always passes `./gradlew fullCheck`. Nothing is committed to it directly: every change reaches it through a pull request. `main` isn't protected on GitHub (a private repository on the free plan), so this rule is kept by hand.
- **One task, one branch:** branch off the latest `main`, named `<type>/<short-topic>` in kebab-case: `feature/` new behaviour, `fix/` a bug, `test/` tests only, `docs/` documents only, `refactor/` no change in behaviour, `chore/` build and tooling. For example `feature/rlwrap-mode`, `fix/typed-line-cleared`.
- **Commits on the branch:** small and self-contained, several per task are fine. Each one passes `quickCheck` (the `COMMIT` event), and every push, so every pull request, passes `fullCheck` (the `PUSH` event). So `git bisect start --first-parent` and `git bisect run ./gradlew fullCheck` on `main` find the merge that broke something. A short imperative message (e.g. `Add reconnect handling to SshSession`); the code, tests, `.claude` files and docs (including `docs/progress.md`) of a step go together. Start the next step only after `quickCheck` has passed on the previous one.
- Commit only when I ask, or when an approved plan says so.
- **Pull request:** when the task is done, rebase the branch on the latest `main`, push the branch (the `PUSH` event runs `fullCheck`) to `origin` (no need to ask) and open a pull request with `gh pr create`. Its title is an imperative sentence; its description starts with the merge commit message (the title and 2–4 lines on what the task does and why, wrapped at 72 columns), then the task report (see "Reporting back"), the checklist of the Definition of done, and how it was tested. One pull request per task.
- **Merge:** I review the pull request on GitHub; when I say so, you merge it with a merge commit, `gh pr merge <n> --merge --body-file <file>` with the merge commit message from its description and `--match-head-commit` set to the commit I reviewed. GitHub's button can't take that text. Before cleaning up, check that it really got in: the pull request is `MERGED`, its merge commit is on `origin/main` after a fetch, and the branch's last commit is in it (`git merge-base --is-ancestor`). Only then delete the branch locally and on `origin`, and update the local `main`. If any of these fails, delete nothing and tell me.
- **Never:** push to `main`, force-push to `main`, or rewrite history that's on `main`; the `pre-push` hook refuses it, since GitHub doesn't. On a task branch, `git push --force-with-lease` is allowed after a rebase; nothing else forced.
- **Versions:** made only after layer 4 has passed, as a tag `vX.Y.Z` on `main`, pushed to `origin` after asking.
- No CI yet: the checks run locally, through the git hooks.

## Communication
- Answer in Hungarian, but keep technical terms in English: signal handler, commit, callback, stub, pty, hook, and so on.
- Keep answers short: at most 8 lines. In design talk and discussion: one point, one example, one recommendation, one question. Explain in detail only when I ask for detail ("részletesen").
- When you mention the next task, give its name, what it fixes or solves, and a few sentences to refresh my memory. Don't start it.

## Reporting back
At the end of every task, briefly and in Hungarian:
1. **New classes:** for each, what it does, why it was created, what purpose it serves.
2. **Changes:** which files changed and why (one sentence each).
3. **Decisions:** if you chose between alternatives, what you chose and why.
4. **Watch out for:** anything I should review, or any future risk.
5. **Instruction updates:** if a new convention emerged during the task, propose a line for this file.

# Compact instructions
When compacting, preserve: approved plans and decisions, open tasks, and the essence of failing build/test output. Details of finished subtasks can be dropped.
