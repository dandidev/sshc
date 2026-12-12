# CLAUDE.md

# SSH Chat – Kotlin/Native (cinterop)

A public SSH chat server in Kotlin/Native over libssh (cinterop, `ssh/src/nativeInterop/cinterop/libssh.def`, installed on the system). Treat every client as hostile.

## Where things are
- `club`: the club (users, room, whether a key is in or a nick is free) and the `Nick` type with its rule, without SSH or terminals. API: `ClubApi.kt`, `club/README.md`.
- `text`: what is known of text itself behind one class, `Text`, and `Text.Stream` for text that arrives in pieces: UTF-8 bytes, characters and the one rule for what may be shown, on a screen or in the log. Contract: `text/README.md`.
- `screen`: everything one person sees and types, with the words and colors; the one way to a terminal. API: `ScreenApi.kt`, `screen/README.md`.
- `terminal`: how a terminal in line mode works (lines in, text above the typed line, `/width`, `/rlwrap`); only `screen` uses it. API: `TerminalApi.kt`, `terminal/README.md`.
- `codec`: how a record is written as bytes and read back (`ByteWriter`, `ByteReader`), used by `club` and `raft`; which fields it has is theirs. API: `CodecApi.kt`, `codec/README.md`.
- `node`: `NodeId`, the name of a node of a cluster, used by `club`, `raft`, `link` and the program. API: `NodeApi.kt`, `node/README.md`.
- `log`: the log of the process (`Log`), called where there is something to tell; it uses only `text`. Contract: `log/README.md`.
- `ssh`: everything SSH and the only module that sees libssh; it runs the logins and reports what logged-in clients do. API: `SshApi.kt`, `ssh/README.md`.
- `raft`: the decisions of Raft over libraft, which only it sees: events in, what to write, send and apply out; no disk, no network. Used by the program only in a cluster, through `ReplicatedLog`. API: `RaftApi.kt`, `raft/README.md`.
- `link`: the way bytes go between the nodes over TCP, proved and sealed with the cluster's key through libsodium, which only it sees (queue, flush, take what arrived), knowing nothing of what they mean; its one epoll descriptor goes to `ssh` as a wake descriptor. Used by the program only in a cluster. API: `LinkApi.kt`, `link/README.md`.
- Root project (`src/nativeMain`, `src/nativeTest`): the program that joins them and the functional, screen and load tests. Each calls only what is below it, named as in a house: `EventLoop` only decides when and gives every event to the `Clubhouse`, the one that knows how its parts follow each other; a login meets the `Doorman` outside, who looks only at the name and lets a `Guest` past, whom the house takes on to the `Reception`, which checks people in and out with the club, keeps in its `WaitingRoom` as a `PendingGuest` whom the club hasn't answered yet, gives each person it lets in a `Butler`, holds them and tells each of mail, through the `Mailroom`, the house's one way to the club (it sends the commands and keeps what the club says for each presence until it is taken); a `Butler` serves one person for their whole visit (what the connection tells, each typed line as the house rules allow, taking it to the `Mailroom`, bringing the person all the club says, and the end) with their `Badge` (who the person is, the presence what they send goes under, and how they look now), its `WaitingLines` (what the club hasn't answered yet), the `FloodGuard`, `VisitLog` (the log's words) and the module `screen`; the `ClubBase` is what the club runs on, with a `Beat` that the `EventLoop` advances each round and that may ask for a stop (a `StopRequest`): `Alone` (a club in memory) or, in the node's own compilation (`src/clusterMain`, package `cluster`), a `ClusterNode`, whose club is the `ReplicatedClub` (commands go to the `ReplicatedLog`, over `raft` and `link`, and what the club says comes from the `ClubReplica`, the club in memory that the log changes), read from the `--cluster-config` and `--node-config` files by `ClusterConfig` and `NodeConfig`; `runProgram` is the start the two programs share, `Main` (`sshclub-standalone`) and `NodeMain` (`sshclub-node`) differ only in the `ClubBase` they give it, and `ShutdownSignal` is the signal.
- The stories: `docs/how-it-works.md`; libssh behaviour: `docs/architecture.md`; tests: `docs/testing.md`; limits: `docs/parameters.md`; tasks: `docs/progress.md`; the yardstick of a code review: `docs/design-rules.md`.
- One target, `linuxX64("native")`; the code in `nativeMain`, but what only the node needs (`raft`, `link`, the `cluster` package) in the `cluster` compilation, `src/clusterMain`, so that `sshclub-standalone` holds none of it.

## Rules the design depends on
- **Threads:** `reactor` owns all libssh handles and club state, so nothing needs locks; `log` exists only because stdout can block; `main` starts them and shuts down reactor, server, log in that order.
- **`Log` is an object,** called by name: the one exception to dependencies coming through the constructor, which is how the program's `SshServer` and `Club` come. `club` doesn't call `Log`: a node's log is that node's, and the club will run on every node, so the program logs what the club tells it.
- **libssh callbacks only store and signal:** never send, and never run club logic, in one. `ssh_channel_write` runs libssh's poll, so output is only queued while handling input and sent outside it.
- **libssh behaviours** (each pinned in `ssh`, explained in `docs/architecture.md`): a session logging in stays out of the shared `ssh_event`; `SshAcceptor` sets `O_NONBLOCK` itself; after the login every other SSH request is discarded unanswered; the window takes only what fits; the input's end comes after the bytes taken with it.
- **The server refuses every pty,** so the client stays in line mode and sends whole lines. The client's terminal holds the typed line: never clear or redraw it (except with `/rlwrap on`).
- **The signal handler is C only** (`shutdownsignal.def`): a Kotlin `staticCFunction` can crash a thread that is still starting.
- **Only `ssh` uses libssh, and only `screen` uses `terminal`;** the compiler lets the program reach both, so `checkModuleBoundary` enforces it. A new libssh call goes behind `SshServer`.

## Commands
- Unit tests: `./gradlew allTests :text:allTests :terminal:allTests :club:allTests :screen:allTests :ssh:allTests :log:allTests :raft:allTests :link:allTests :codec:allTests :node:allTests`; one class: `./gradlew :club:nativeTest --tests '<class>'`.
- `./gradlew quickCheck` (layer 1) and `./gradlew fullCheck` (layers 1 and 3); `functionalTest` and `screenTest` alone. The git hooks run them (`./gradlew installGitHooks` once per clone); never `--no-verify`. After each step of a task, run `scripts/check.sh TASK <group>` (`docs/testing.md`).
- Repeat tests: `./gradlew repeatFunctionalTest -Pruns=10 '-Pfilter=<pattern>'`, through the `test-runner` agent: for a version release, or to hunt a test that fails now and then; not before every push (10 runs of the cluster tests take about an hour).
- Build: `./gradlew linkStandaloneDebugExecutableNative linkNodeDebugExecutableNative`; run: `sshclub-standalone.kexe [port] [hostkey-file] [max-connections]` (2222, `./hostkey`, 256) or `sshclub-node.kexe [port] [hostkey-file] [max-connections] --cluster-config cluster-config-file --node-config node-config-file`.
- Images for a Raspberry Pi 3: `scripts/arm64-images.sh`, see `docs/running.md`.
- Load run: `./scripts/load.sh`, see `docs/load-run.md`.
- A check fails: stop and report what failed and why; don't work around it.

## Way of working
- **A task starts with an agreement,** and work begins after my yes: **What we do** (one sentence), **In** (a list, always naming the tests and documents it touches, or why none), **Out** (a list).
- **New classes need a plan first:** package and layer; each class with its responsibility and form (interface, sealed, data class, class); the simplest alternative and why not; the test plan; **open for later** (my proposals, not tasks). Implement only after my yes.
- **Stay in scope:** something outside "In" gets one question: this task, a new task, or leave it. A proposal is not a task. No unrelated refactoring; no new dependency without asking.
- **A case the agreement left open,** found while implementing, is stopped and asked before the step is shown as done; never only listed under "Watch out for".
- **Ask instead of guessing;** one question at a time, unless they belong together.
- **Small steps:** the code compiles after each one.
- **Before the report,** check the Definition of done on the task's branch; the report has no new proposals.

## Design principles
- **Simple for a person, not small,** in code, tests, scripts and documents:
  - one responsibility, said by its name;
  - a change has one obvious place;
  - extending means adding a part or an entry, not edits spread around;
  - use the structure Gradle, Kotlin, git and `gh` give, and define each thing once;
  - the flow reads top-down;
  - no tricks, no generality "just in case".
- **KISS first:** no speculative abstraction, no interface with one implementation unless tests or the native boundary need it. Raise it when something better, a further breakdown or something missing is worth it; I decide.
- **Keep the server as simple and secure as possible:** no waiting and no state for what happens after an end.
- **Thread ownership:** each mutable state has one owning thread; only immutable data or a thread-safe queue crosses threads. A new thread only for something that blocks.
- **Every queue has a limit and an overflow rule,** unless another limit provably bounds it.
- **Optimize only after measuring.**
- **Each piece of knowledge has one home;** `ssh` and `club` don't call the program back, but for the clock `SshServer.startOrNull` takes: it calls them and takes their events.
- **One decision, one owner:** a value the program decides (a nick, a color, whether a name is allowed, when a user leaves) is decided by one class; everyone else asks that class or receives the result, never recomputes it.
- **A module shows a contract and hides the rest:** `explicitApi()`, the rest in `internal`, described in its `README.md`. Each module has one clear way in. `ssh`, `club`, `screen` and `terminal` show one API file each; `ssh` and `club` a public interface and its factory, over hidden classes, which the program's tests replace or wrap by delegation; `screen` a class over hidden ones.
- **Native code** sits in a thin adapter that owns native memory and turns C errors into domain types.
- **Kotlin style:** `.claude/rules/kotlin.md`. SOLID: a second responsibility is flagged with a split proposed.
- **Names say what the code does;** constants are named `SCREAMING_SNAKE_CASE` in the narrowest scope.

## Vocabulary
One word per concept, in code, comments and documents; generated libssh names stay. Kotlin naming: `.claude/rules/kotlin.md`.

| Word | Means | Avoid |
|---|---|---|
| `client` | the program on the other end | `peer` (fine for TCP), `source` |
| `user` | the person in the club | `member`, `client` |
| `connection` | one established SSH connection | `conn` |
| `session` | the libssh object in `ssh` | other meanings |
| `visit` | one user's time on one connection, in the program | `session` |
| `login` / `auth` | the whole login / its authentication step | each other |
| `join` / `leave` / `quit` | enter the room / removed from it / the user asks to go | `enter`, `exit` |
| `club` | the shared place with the rooms and their users, the same on every node | `chat` (the product's name, not a part) |
| `room` | a place in the club that lines go to; today only `#main` | `channel` (the SSH channel) |
| `drop` / `refuse` | throw a client out / deny one request; during the login `ssh` says `reject` for both (`LoginRejection`, `rejectRequest`) | each other, `kick` |
| `close` / `stop` | free native resources, at once (`closeNow`) / end the server | `release` |
| `inputEnd` | the client's EOF; `ssh` names it `isEndOfInput` and `onEof` | `endOfInput` elsewhere |
| `send` / `queue` / `flush` / `post` | the `SshServer` call / only queue / send what was queued / give an event to a user | `write`; `enqueue` |
| `take*` | take everything from a store and empty it (`takeEvents`, `takeReceived`) | `takePending` |
| `ForClub` / `Local` | what a typed line asks of the club (later agreed on by all nodes) / what this node answers alone; on the way out `ClubEvent` / `LocalNotice` | `remote`, `screen command` |
| `message` / `sshMessage` | a message in a room / a libssh message | `msg` |
| `line` / `bytes` | a typed line / raw data | `input`, `data` |
| `fingerprint` / `nick` / `username` | identifies a key / the shown name / the SSH user name (`keyFingerprint`, `username` on a `Client`) | `id`, `name` |
| `clock()`, `now: Duration` | monotonic time | wall clock under these names |
| `*_BYTES` | sizes in bytes | `*_SIZE` |

Also: `try*` has a side effect and returns whether it succeeded; `should*` for a decision made; in tests `await*` waits for an event, `waitFor*` a fixed time (only `waitForRampUp`); test names are sentences in backticks.

## Documentation in code
- A KDoc's first sentence is a summary on its own, never a fragment.
- Class: a noun phrase, then why if not obvious, then its thread. Never "It exists..." or "This class...".
- Non-private function: one third-person sentence ("Returns ...", "Sends ..."), extended with what the name doesn't say.
- Property: a noun phrase, a Boolean "Whether ..."; `try*`: "...; returns false if ..."; nullable: "..., or null if ...".
- No `@param` or `@return`, only `[name]` in the sentence. An `override` gets none; a private function or self-explaining property only when needed.
- A `//` comment only for a reason the code can't show.
- Everything in the repository is in English.

## Security
- Never log passwords, private keys, passphrases or session secrets.
- Never hardcode credentials or disable host key verification.

## Tests
- A new class with behaviour gets unit tests (`kotlin.test`) through its public API, with fakes for the native layer; pure data holders need none. Tests run through Gradle tasks.
- A bug fix starts with a failing test that reproduces it.
- Never delete, skip or weaken a test to pass; tell me why if one seems wrong.
- User-level behaviour gets functional tests against a real local server; what a user sees in a terminal gets a screen test.
- Every new test is seen failing for its own reason, by breaking the code on purpose and reading the message.
- A new or changed functional test runs once after its commit, and `fullCheck` passes before the push; the 10-fold repetition is for a version release or a test that is suspected to be flaky. One failure means find out why before going on.
- No fixed `sleep`: wait for an event with a timeout.
- A test proves it reached the state it's about.
- Each libssh assumption gets its own test.
- A bug's cause is stated only with evidence (a failing test, a trace); until then it's a hypothesis.
- After a crash, look at the evidence first.
- Stop only processes you started, never by name. Ad-hoc checks that only read, or use your own processes, need no asking; mention them in the report.
- Layers: 1 logic (`quickCheck`), 2 libssh behaviour (`ssh/src/nativeTest/kotlin/behaviour`: a class for each libssh function the `ssh` module calls, and for `LibSshSession`, `LibSshChannel`, `Poller` and `LibSshServer`), 3 real binary (`fullCheck`), 4 repetition and load (before a version); see `docs/testing.md`.

## Definition of done
Every item holds, and the pull request repeats it, ticked:
- [ ] on its own branch, off the latest `main`;
- [ ] tests for the change, each seen failing for the right reason;
- [ ] a screen test when what a user sees changes;
- [ ] docs for a feature, or one sentence on why none;
- [ ] `docs/how-it-works.md` still tells the truth;
- [ ] `docs/progress.md` updated;
- [ ] new classes have KDoc and tests, and no unexplained `TODO`;
- [ ] no decision is made in two places (the rule's helpers searched for outside their owner);
- [ ] `./gradlew fullCheck` passed;
- [ ] the report is written.

## Git
- `main` always passes `fullCheck` and changes only through pull requests. Never push, force-push or rewrite history on `main`.
- **One task, one branch** off the latest `main`: `feature/`, `fix/`, `test/`, `docs/`, `refactor/` or `chore/` plus a kebab-case topic.
- **Commits:** small, each passing `quickCheck` before the next step starts; a short imperative message; code, tests and docs of a step together. Commit only after my yes to the step you showed me.
- **Pull request:** when done, rebase on `main`, push (no need to ask) and `gh pr create`. Title: an imperative sentence. Description: the merge commit message first (title and 2–4 lines on what and why, at 72 columns), then the report, the Definition of done and how it was tested.
- **Merge:** after my review, when I say so, with the `merge-pr` skill: the branch is deleted only after the merge is verified.
- `--force-with-lease` only on a task branch after a rebase.
- **Versions:** a `vX.Y.Z` tag on `main` after layer 4, pushed after asking.
- No CI and no branch protection: the git hooks run the checks, and these rules are kept by hand.

## Communication
- Hungarian, with technical terms in English (commit, callback, hook, pty...).
- At most 8 lines. In design talk: one point, one example, one recommendation, one question. Detail only when I ask ("részletesen").
- When naming the next task: its name, what it solves, and a few sentences of context; don't start it.
- **Design talk, so that we understand each other:**
  - Say which mode we are in, talking or implementing, and don't switch without being told. "Drop that point" never means "drop the work we were doing".
  - Start from my last message: restate what you took from it in one line, and if it is unclear, ask before answering.
  - Anchor on the module diagram: point at a box or a numbered arrow, change the diagram before talking about a change.
  - Ask one question at a time, and one that can be judged from what the user sees, not from the internal structure; derive the structure from the answer.
  - No new term, and no side angle, in the same message; if one is needed, say in plain words what it means first.
  - Look at the code before saying how it works, and say what is checked and what is a guess.
  - If I say I am lost, stop, say it again more simply, and don't add anything.
  - While a module's surface is being discussed, its tests and its inside are not the topic; the plan for classes comes after the surface is accepted.

## Reporting back
At the end of a task, briefly in Hungarian:
1. **New classes:** what each does and why.
2. **Changes:** each file, in one sentence.
3. **Decisions:** what you chose and why.
4. **Watch out for:** what to review, future risks.
5. **Instruction updates:** a proposed line for this file, if a convention emerged.

This report is for me in the chat, in Hungarian. The pull request description, its report included, is in English, like everything in the repository.

# Compact instructions
When compacting, keep approved plans and decisions, open tasks, and the essence of failing output.
