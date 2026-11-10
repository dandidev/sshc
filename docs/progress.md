# Progress

State: commit `86329d6`, 2026-11-04, version `0.1.0`.

This file holds the only task list. A task moves out of it into "What's done" when it's finished. A new item goes in only after the user has decided on it.

## Goal of the current task
Put the tests in order and build them up in layers. Whatever isn't covered gets a test, so that after a bug it's quickly clear which change caused it.

## Tasks by version

### Structure (now, before the rest of 0.1)
A review against SOLID and the OOP rules in `CLAUDE.md` found where a small change spreads over many parts. In this order, each with its own plan:

1. **One output path:** a user gets output two ways: events through `Room` and `render`, and raw text from `ChatSession` (`/help`, `/width`, `/rlwrap`, usage, the message limit). So who sees an output is decided in two places, and user texts are also in `DropReason`, `Reactor` and `Connection`, although `Render.kt` should be the only place. One path would let visibility be set in one place, later even from a parameter.
2. **Command table:** a new command today means edits in up to seven places: the constant, `ParsedLine` and `parseLine` in `Input.kt`, `ChatSession.handleLine`, `HELP_TEXT`, and for others to see it `Room`, `ChatEvent` and `render`. One entry per command would keep them together.
3. **`ChatSession` split:** it carries commands, the message limit, the output mode (prompt, `rlwrap`, above the typed line) and the `/width` query, four reasons to change.
4. **Chat decisions out of the SSH adapter:** `Reactor` formats log lines, `Login` cleans the nick and writes the `Connect` line. The log part belongs to "User events in the log" in 0.2.
5. **Packages:** inside `chat/internal`, the room and the client text are one package, so that layer doesn't show and the compiler doesn't guard its direction. Between the modules it does.
6. **The login into `ssh`:** `Login` moves into the module `ssh`, which then hands over logged-in clients; the login's steps stop showing in its API. `ssh` gets `explicitApi()`, its `internal` package and a `README.md`.
7. **The channel into `ssh`:** what a channel needs from libssh moves into `ssh` too: output that waits for the client's window, the order of a quit (exit status, EOF, close), the end of input reported before the bytes, and when a session may join the shared `ssh_event`.

### 0.1 (after the structure tasks)
In this order, after approval:

1. **Timing-dependent tests:** the reset storm test catches the old bug in only about 1 of 5 runs. No reliable test protects immediate delivery or the order of EOF.
2. **Layer 2, libssh assumptions:** a test for each one. Among them, it isn't directly proven that `ssh_channel_write` can call back into `onData`.
3. **Nick spoofing:** `isDisplayable` lets zero-width characters through. So `alice` plus U+200B would count as a different nick that looks the same, and U+200B plus `* text` would get past the removal of the leading `*` and could look like a server notice. Found by reading the code, not reproduced yet.
4. **Layer 4, repetition and load:** a version is made only after this has passed. A realistic chat run exists (`scripts/load.sh`); still open: which runs count as passing, and a load test with many users.

### 0.2 (next)
- **User events in the log:** log every event of a user's connection, so that the log alone shows what happened to them.
  - **Leaving:** a line when a user quits, closes with EOF, loses the connection or is dropped. Today only a drop is logged.
  - **Refusals:** whatever the server refuses gets a line with its reason. Today `Drop` covers the rules in `DropReason`, but a failed login (`LoginStatus.Failed`) and a refused password login or `exec` leave no line.
  - **Telling users apart:** the key fingerprint (SHA256 hash) and the nick identify a user and their connections, so every line about a user carries them once they're known. Before that, as with a refused connection, the line holds the event and the IP.
  - **Linking IP and hash:** the `Connect` line holds the hash, the nick and the IP together, and later lines with a hash leave the IP out. So a failing attempt from an IP can be traced to a user who logged in from it. It's only likely, not proof: users behind one NAT share an IP.
  - **Nick changes:** a line with the old and new nick.
  - **Never logged:** message contents, in line with the rules on secrets. Client text stays sanitized, as `toLogField` and `LogQueue.enqueue` do today.
  - **Log limit:** `QUEUE_CAPACITY` stays: under an attack the oldest lines may be lost.
  - **Design (proposed, not approved yet):**
    - **Tool (work in progress):** keep our own `LogQueue`, with no new dependency: a library wouldn't replace its bounded queue and own thread, which keep a stalled stdout from blocking the reactor. It keeps writing to stdout, and whatever runs the server (such as systemd's journal) stores and rotates the output.
    - **`LogEvent` (sealed interface, in `LogEvent.kt`, next to `LogQueue`, without libssh):** the closed list of what can be logged, in data classes: `Connected`, `Left`, `Dropped`, `Refused`, `LoginFailed`, `NickChanged`. Its one formatting function is the only place that knows the line format.
    - **`LeaveReason` (enum):** `QUIT`, `EOF`, `CONNECTION_LOST`, `SERVER_SHUTDOWN`. `Connection` decides it, so `ChatSession` has to tell `/quit` and EOF apart. A connection ends with exactly one line: `Left` or `Dropped`.
    - **`LogQueue`:** a new `enqueue(event: LogEvent)` adds the time, and the free-text `enqueue` stays for lines such as `Server stopped.`
    - **Nick changes:** `Room` gets a constructor lambda and reports only real renames. It doesn't see `LogQueue`.
    - **Simplest alternative:** more `logQueue.enqueue` strings where things happen. Rejected: the format is already spread over `Reactor` and `Login`, and each new line would spread it further, without one tested place.
    - **Move `Connect`:** today it's written at authentication, before the final nick is known, so a second `alice` is logged as `alice`, not `alice-2`. It moves to `Reactor.createConnection`, after `joinChat`.
    - **Exception to the IP rule:** a drop after authentication but before `Connect` has no `Connect` line to link to, so it holds both the hash and the IP.
    - **Log flood:** non-public-key auth requests don't count towards `MAX_AUTH_REQUESTS`, so a client could push useful lines out of the queue. At most one `Refused` line per login. A refused pty isn't logged, because it's normal for every client that doesn't use `-T`.
    - **Lines:**
      - `Connect;alice-2;SHA256:abc;203.0.113.7`
      - `Left;QUIT;alice-2;SHA256:abc`
      - `Drop;FLOODING;alice-2;SHA256:abc`
      - `Drop;TOO_MANY_CONNECTIONS;203.0.113.7`
      - `Drop;INVALID_NAME;SHA256:abc;203.0.113.7`
      - `Refused;PASSWORD;203.0.113.7`
      - `LoginFailed;203.0.113.7`
      - `NickChanged;alice;carol;SHA256:abc`
    - **Tests:** unit tests for the format of each event, for `Room` reporting only real renames (not a taken or unchanged nick), and for `ChatSession` telling `/quit` from EOF. Functional tests against the real log: quit, EOF, a vanished client, shutdown, the final nick in `Connect`, a dropped user's hash, and one `Refused` line for many password attempts. The existing checks of `Drop;NOT_READING` and `Drop;FLOODING` move to the new format.
- **Ban command:** a `ban` command on the server side. What it bans and how it's given are still to be decided.
- **Reactor loop:** the more readable structure the user asked for isn't fully done.
- **README:** in English and short, linking to the other documents instead of repeating them. Outline:
  - **Intro:** what the program is, a hobby project, practice with Claude Code, and its state: not a finished version, so not for production use yet.
  - **Quick start:** requirements (`linuxX64`, libssh on the system), build, creating a host key, starting the server.
  - **Connecting:** the `ssh -T` command, why `-T` (`PTY allocation request failed`), the need for a public key, and the chat commands (`/nick`, `/color`, `/help`, `/quit`). Optionally a terminal example or screenshot of a chat.
  - **Development:** the tools and technologies, running the tests (`./gradlew quickCheck`, `./gradlew fullCheck`), and links to `docs/parameters.md`, `docs/progress.md` and `CLAUDE.md`.
  - **Security:** a public server with no allow-list that accepts any key and treats every client as hostile, and what it logs and doesn't (never message contents).
  - **License:** goes together with the `LICENSE` task.
- **LICENSE**

### 0.3
- **Several rooms:** today there is one room. More rooms need their own design for scaling, and their own load testing.

### Not decided yet
These stay here so they don't get lost. They aren't tasks until the user decides on them.
- **Silent client:** the `NOT_RESPONDING` idea (`ssh_send_keepalive` plus `TCP_INFO`) worked in one trial, but isn't decided.
- **Release binary:** `functionalTest` runs only the debug binary, so nothing tests the release one.
- **Missing tests:**
  - The internal classes of the module `ssh` (`SshListener`, `ActivityWatcher`, `LibSshServer`, `LibSshSession`, `LibSshChannel`) have no unit tests, only functional ones.
  - No layer 2 tests run directly on `LibSshSession` and `LibSshChannel`, for example that sending can run the poll.
  - **A login that ends on its first step (found by `ReactorTest`):** `admitNewConnection` closes a login whose first `advance()` isn't `Pending`, so a `Ready` one is closed, and a `Dropped` one isn't logged. Unlikely today, since the key exchange is never done on the first try, but nothing guarantees it.
  - `ChatSession`'s two flags (`isQuitRequested`, `dropReason`) could become one closed state the same way, with "`ChatSession` split".
  - `Reactor` could read one public sealed state of a `Connection` instead of `shouldClose`, `dropReason` and `isClosed`, once it has unit tests.
  - `Connection`'s two drop rules (`NOT_READING`, `INPUT_OVERFLOW`) could live in one place with `DropReason`, as the command table would for commands.
  - `SshSession` serves both the login and the connection, 13 members in one contract; it could be split if that gets in the way.
  - No test mentions `LOGIN_TIMEOUT` or `INPUT_OVERFLOW` by name.
  - Nothing tests rekeying.
- **Gaps in the log design:**
  - `kex error` and `accept error` lines have no time or IP, and aren't in the `LogEvent` list.
  - Many `Drop;TOO_MANY_CONNECTIONS` lines could push useful lines out of the queue.
- **Outdated notes in this file:** the state line names an old commit, and "Files involved" misses several files, such as `SshListener`, `LogQueue` and `Sanitize`.
- **Key exchange on the reactor (hypothesis, needs measuring):** an expensive algorithm, such as 8192-bit DH, could hold up everyone while it runs.
- **Bad startup arguments (hypotheses):**
  - The result of `ssh_bind_options_set` isn't checked, so a bad port value might fall back to the default port.
  - With `max-connections` above the open file limit, a failing `accept` might make the server spin and flood the log.
- **Moderation beyond the ban command:** there is no ignore or kick.
- **Idle connections:** the chat has no idle timeout, so an idle client can hold its place forever.
- **Deployment:** there is no systemd unit, and nothing describes running as a non-root user.
- **Publishing:** there is no git remote or CI, although the README and LICENSE are planned.
- **More commands:** for example `/who`.

## What's done
- **`chat` without SSH:** the modules are cut by what they know. `chat` is everything chat and depends on no module; the root project is the program, and the event loop, `Login`, `Connection`, `Admission`, `RateLimit`, `Inbox`, `OutputQueue`, `DropReason` and `LogQueue` moved into it with their tests and fakes. `chat` shows a contract and hides the rest: `explicitApi()` makes each declaration say whether it belongs to it, the contract's files sit at the package root (`Chat`, `ChatSession`, the name rules, `CRLF`), and the rest is in `chat.internal`. [chat/README.md](../chat/README.md) describes it. `Chat` is new: `newSession` gives one `ChatSession` per user, so the program never touches the room. The program gives each session its message limit as `tryTakeMessage`, and the session says `isFlooding` instead of a `DropReason`; a user's events wait in `ChatUser` itself, which calls `onEvents` once. `chatReactor()` is gone, as `Main` builds the `Reactor`. Probes confirmed that `chat` can't import `ssh`, and that the root can't reach `Room` or the constructor of `ChatSession`. `ChatColor` is `NickColor`, as it colors a user's nick wherever it shows, not the whole chat. `ChatTest` has four tests, each seen failing for its own reason. No behaviour changed for users.
- **`Hub` is `Room`:** the chat room's class has the name the documents already used for it (a user joins and leaves the room); `HubTest` is `RoomTest`. The entries below keep the old name, as they were written. No behaviour changed for users.
- **The module `chat`:** the chat server moved out of the root project into a Gradle module of its own, package `io.github.dandidev.sshc.chat`, with its unit tests and fakes. The root project only puts things together: `Main` builds the reactor with `chatReactor()`, `ShutdownSignal` stays with it, and the functional, screen and load tests test the binary. `chat` shows the root only `Reactor`, `LogQueue`, `DEFAULT_MAX_CONNECTIONS` and the seven limits the root's tests measure against; a probe confirmed that `Hub` can't be reached from the root. `quickCheck` and `fullCheck` run `:chat:allTests`, and `checkLibsshBoundary` reads the module's sources. No behaviour changed for users.
- **Working agreement:** `CLAUDE.md` (Way of working) now starts every task with what we do, what is in, including its tests and documents, and what is out, and work begins after a yes. Anything outside "In" is one short question: into this task, a new task, or leave it. The end is a short report, after the Definition of done is checked on the task's branch. One topic per message.
- **The module `ssh`:** libssh is an external library, so it got a Gradle module of its own, the only one with the libssh cinterop, and the app builds on its API. The API has three groups: `SshServer` (with `openSshServer`) waits and accepts clients, `SshSession` (with `SshRequest`, `KeyExchangeStatus`) is one client's protocol, and `SshChannel` (with `SshChannelEvents`) its bytes. Everything else is internal, which the compiler enforces across the module boundary: `LibSshServer` with `SshListener` and `ActivityWatcher` (once `Poller`), `LibSshSession`, `LibSshChannel`. libssh's bindings still reach the app through the module, so `checkLibsshBoundary`, part of `quickCheck` and `fullCheck`, fails if the app's main code uses libssh. `Main` opens and closes the server; `Reactor` sees no native class, and gets the shutdown request as a lambda. `ReactorTest` tests it round by round with `FakeSshServer` (5 tests). `docs/architecture.md` draws the module. No behaviour changed for users.
- **End of input before buffered bytes (fix):** a script that sent a line and its EOF at once lost the line in about half of the runs of "a script can send a message through OpenSSH": joined and left in one round, without the message. Bisected to `e17bba9`, which put the end of input in the inbox and assumed it would come after the bytes; 20 runs passed before it and 7 to 13 of 20 failed after. `joinChat` reads bytes that libssh already held, and a test that reports the end while reading them reproduces the loss; so `processInput` now applies the end after all the bytes taken with it, as the flag did before. The functional test passed 20 of 20 runs afterwards. It got through `fullCheck` and the push of PR #6 because each functional test runs once.
- **`Connection` without built-in parts:** it gets its `ChatSession` through the constructor. `OutputQueue` holds the output for one client until its window has room; the reactor builds it first, so the chat enqueues into it and the connection sends from it without knowing each other. Its life is a sealed `Phase` (`Open`, `Quitting`, `Ending`, `Closed`) instead of five flags; the end of input waits in the inbox as `ClientInput.InputEnd`, and `processInput` applies it after all the bytes taken with it. `isReleased` is now `isClosed`. Eight new `ConnectionTest`s pin the lifecycle (nothing sent or delivered during a quit, how drop reasons replace each other, a closed connection still counts as one to close), and `OutputQueueTest` has five. No behaviour changed for users.
- **libssh adapter:** the package `native` alone imports libssh and `kotlinx.cinterop` (besides `Main`). `LibSshSession` owns the `ssh_session`, turns each libssh message into a `ClientRequest`, answers and frees it, computes the fingerprint, and frees the session, its channel and the poller entry in order; `LibSshChannel` owns the `ssh_channel` and its callbacks; `Poller` owns the `ssh_event`; `SshListener` and `ShutdownSignal` moved there. `Login` and `Connection` see only `ClientSession` and `ClientChannel`, so `LoginTest` and `ConnectionTest` test them with fakes (30 tests). No behaviour changed for users. How a connection calls libssh is drawn in [architecture.md](architecture.md).
- **Load run:** `scripts/load.sh` starts a release server and a room of 20 bots that join at random in the first 2 minutes and say the lines of Toldi in turn, a message every 1–5 s, with a few talkers, many occasional users and some readers. A person can join from 127.0.0.1 with `ssh -T`. A line each second shows the bots, messages, latency, and the server's CPU and memory; at the end or on Ctrl-C the bots leave, the server stops, and `report.html` shows charts. Two 20-minute runs, with 20 and 60 users, were clean: every message reached everyone, p95 latency 2.7 and 6.9 ms, server memory flat at 17 and 19 MiB. How to run it and the saved results: [load-run.md](load-run.md).
- **Line mode:** the server refuses the pty, so the client's terminal edits locally and sends whole lines. The echo and the code behind it are gone.
- **Prompt:** the client sees `nick: ` before their text, after the welcome and after every Enter, with the current nick and color.
- **Tests by event** ([testing.md](testing.md)): Gradle defines the test groups, and runs `functionalTest`, `screenTest` and `checkTest` only when their inputs changed since the last pass; `scripts/check.sh <EVENT>` runs the group an event needs (`TASK <group>`, `COMMIT` → `quickCheck`, `PUSH` → `fullCheck`), prints a short result and keeps the log in `build/reports/check/`; the git hooks in `.githooks` send `COMMIT` and `PUSH` (`./gradlew installGitHooks` once per clone), and I send `TASK` while working. `scripts/test-check.sh` tests the script and the hooks. Before, a Claude Code hook guessed the event from the command text, with `scripts/verify.sh` around Gradle: both are gone. The Definition of done is a checklist that every pull request repeats; after a merge, cleaning up waits until the merge is confirmed. `CLAUDE.md`, for the whole project: simple means simple for a person, not small; the structure a tool gives is used as it is, and nothing is defined twice. Open for later: `RELEASE` with what layer 4 needs (task 4); CI sending `PUSH` for every pull request; running groups in parallel once the timing-dependent tests are stable.
- **Screen tests:** `ScreenTest` plays 37 situations in real terminals (tmux) with a plain `ssh -T` and with `rlwrap` and `/rlwrap on`, and checks the whole screen or the cursor: typing while messages arrive, several of them, long ones, after sending, back and forth, at the moment of Enter, Backspace, a typed line longer than a row, the bottom of the screen, both users typing. A known limit is pinned down as exactly as the rest. `fullCheck` runs them. They closed the task of trying the prompt in a real terminal, with two clients and at the bottom of the screen. `Tmux`, `ScreenUser` and `Screen` are the tools.
- **`/rlwrap on|off`:** a second output mode for `rlwrap -A ssh -T`, which holds the typed line and draws it again after each output. On: clear the line, the messages, a new prompt. Off, the default: messages go above the typed line. For this connection only, outside the message limit. A typed line longer than one row stays a known limit without `rlwrap`; what was tried for it (messages below the typed text, a split screen with a scroll region, no terminal code that moves a wrapped line) is in `e0f41ac`.
- **`/width`:** incoming messages are wrapped to the user's screen width, 80 columns until `/width <columns>` sets one (1 – 10 000). `/width` alone asks the terminal with a cursor position report, which the user sends with Enter. `LineReader` returns it as an `InputEvent`, since `EscapeFilter` would otherwise swallow it. Every command is described for users in [commands.md](commands.md).
- **Typed line kept:** an incoming message goes above the line being typed, which moves down unchanged. Before, the server cleared it: the text vanished from the screen but stayed in the client's terminal, so erasing it ate the new prompt.
- **Inboxes:** `Inbox<T>` stores and signals. A libssh callback only stores, and `Reactor` serves the connections that signalled: input first, then events.
- **`doHousekeeping`:** every 500 ms it checks what gives no signal: dropped sockets, deadlines, and output left over from a full window.
- **Drop rules:** `DropReason`, with one log format (`Drop;REASON;IP`).
- **Tests:** 315 tests: 215 unit, 63 functional and 37 screen tests, all passing. They cover reset storms, a full window, `NOT_READING`, a stalled stdout, SIGINT, `QUIT_GRACE`, the connection limit and refused logins and `exec` in separate cases.
- **Repeated test runs:** the `repeatFunctionalTest` Gradle task prints only a summary, and the `test-runner` agent runs it with a cheap model.
- **Signal handler:** it's in C, so a signal on a thread that is still starting no longer crashes the server. The startup signal test failed in 8 of 25 runs before the fix and in 0 of 25 after it.
- **Memory growth after login:** a logged-in client could grow the server's memory with channel-open packets, because libssh keeps every request nobody takes. `Connection` now discards them through a message callback. 300,000 packets took the server to 120 MB before and 27 MB after, the same as packets that libssh doesn't keep.
- **Connection limit:** `max-connections` is a command-line argument, by default 256.
- **Rules:** `CLAUDE.md` now has working, testing and design rules.

## Decisions and why
| Decision | Why |
|---|---|
| After the login, other SSH requests are discarded without a reply | the simplest fix: nothing is kept and no output is added. A reply would be more correct, but could pile up for a client that doesn't read. A limit with a drop would give little, because a client can send `SSH_MSG_IGNORE` packets instead, which libssh handles without any callback. The price is that a client asking for a second session gets no answer, as before |
| Line mode without a pty | waking the server for every key is needless load, and chat messages are short |
| An incoming message goes above the typed line instead of clearing it | the client's terminal holds the line, so clearing it only hid it, and redrawing it would need keystrokes. The price: a typed text longer than a row is split by an incoming message, since the server can't know how many rows it takes |
| The terminal's width is asked with a cursor position report that the user sends with Enter | the answer arrives as if typed, so the server can't take it unseen, and it can't press Enter for the user; asking without a command would put the answer in the middle of a typed line. The price: two Enters, and the user asks again after resizing |
| The input is a sealed `InputEvent`, not a chain of filters | the steps work on different types (bytes, characters, lines), their order is fixed, and this path is where hostile input arrives, so it should read in one go; a terminal's answer is another kind of event, not filtered text |
| Two output modes, chosen by the user with `/rlwrap` | a plain terminal needs the typed line left alone, `rlwrap` needs it cleared and the prompt drawn again, and the server can't tell them apart. Per connection, since remembering it needs a new bounded store |
| Screen tests in tmux, run by `fullCheck` | the faults of the typed line passed every byte-level test: only a real terminal, with the client's line editing or `rlwrap`, shows them. tmux runs without a display and gives keys in and the screen out as text. The price: about 75 s more for each check, and `tmux` and `rlwrap` on every machine that runs it |
| Tests run by event: Gradle defines the groups, `check.sh` maps an event to a group, git hooks and I send the events | each part has one job, and a new event or group is one new line or task. The whole check before every commit took minutes for any step. Earlier versions wrapped Gradle in a step runner of their own and guessed events from command text in a Claude Code hook; they were too complicated to read. No `MERGE_TO_MAIN` event: the push before the pull request already ran `fullCheck` on the same code, so it only comes back as `RELEASE`, before a version. Merge commits keep `git bisect --first-parent` working on `main`. Rejected: several agents running tests in parallel, since Gradle builds one at a time per project and the timing-dependent tests would get less stable; working out the affected tests from the changed code, too much for this size |
| No custom client | not worth maintaining; the price is the `PTY allocation request failed` warning and a simpler experience |
| Chat runs on one thread (`reactor`), with only a `log` thread beside it | no data races or thread hell; `log` is separate because stdout can block |
| One shared `Inbox<T>` on both sides | same behaviour, so both sides evolve together |
| Callbacks don't call chat logic | a callback running during a send caused a crash |
| The signal handler is in C (`shutdownsignal.def`) and only writes to the pipe | a Kotlin `staticCFunction` enters the runtime on whichever thread gets the signal, and crashed a worker that was still starting; reordering startup would only close that one window, and `signalfd` would need C before the runtime starts because the GC threads don't block signals |
| 2 s ramp-up in the idle SIGINT test | it checks a fully started server waiting in its poll, and has no event to wait for; the startup signal test covers the moments before that; it's the one exception to the `sleep` rule |
| An incoming message clears the current line | no old prompts stay on the screen; the price is that a half-typed text disappears from the screen, though Enter still sends it |
| The log keeps its bounded queue and own thread (work in progress: its design is still being shaped) | a stalled stdout must not stop the chat; it came in with `b314f58` without a separate decision, and the user chose on 2026-11-04 to keep it |
| Internal constants stay next to the code that uses them, with no central constants file; a further runtime parameter goes into a `ServerConfig` data class, which `Main` fills from the command line and passes on through constructors | a central file would join unrelated topics and widen visibility, and `docs/parameters.md` already gives the overview; only `max-connections` needs setting at runtime today, so `ServerConfig` waits for a second one |
| The load run is a realistic chat, not a stress test: 20 users, a message every 1–5 s in the room, without a marker in the text | the user wants to watch it from inside the room; the price is a light load, so capacity needs a separate run |
| The bots keep the server's limits, connect from 127.0.0.2 on, and the server gets 5 spare connections | a person can join from 127.0.0.1 with nothing changed in the server |
| Messages are recognized by sender and text, through the poem's order | no marker spoils the chat; a line repeats only after the whole poem, minutes later |
| CPU and memory come from `/proc` in the generator, not from `pidstat` | the live line needs them beside the chat's own numbers, and no extra tool is needed |
| The load generator is a release executable built from the test compilation | it reuses `TestClient` and is optimized, so it doesn't limit what it measures; the price is about 40 s more link time when the test sources change |
| A login runs on its own thread in the generator | it blocks, and on the traffic thread it would delay reading and look like the server's latency |
| The native boundary is two interfaces, `ClientSession` and `ClientChannel`, implemented in the package `native`; `Reactor` still uses the concrete `Poller` and `SshListener` | `Login` and `Connection` hold the rules that matter on a public server, and now have unit tests with fakes. Rejected: thin concrete wrappers only, which would have left them testable only through functional tests; and pure decision functions returning actions, since a login alternates reading and answering, and a list of actions would read worse. `Reactor` stayed concrete to keep the step small |
| `Connection` gets its `ChatSession` through the constructor, and both share an `OutputQueue` that the reactor builds first | the chat needs a place to queue output, and the connection is what sends it, so building the chat outside needed the queue outside too; the queue was also a second job of `Connection`. Rejected: a factory lambda `(enqueue) -> ChatSession`, no new class but harder to read, and the buffer would have stayed in `Connection`. `ChatSession` gets no interface: the tests use the real one |
| `Connection`'s life is a sealed `Phase` (`Open`, `Quitting`, `Ending`, `Closed`), and the end of input waits in the inbox, applied after all the bytes taken with it | five flags allowed combinations that mean nothing, and their rules were spread over the class; a sealed type rules them out when compiling, as `Login.Phase` does. A later drop reason still replaces an earlier one, and an end without a reason keeps it, so the log doesn't change. `shouldClose` stays true once closed, since the reactor can still find a closed connection in its queue of events |
| libssh gets its own Gradle module, `ssh`, with a Kotlin API in three groups, and the app builds on it | an external library needs a part that can be told apart technically, not only by agreement: across a module, `internal` is enforced by the compiler. The groups follow the things with their own life (server, session, channel), each owning its handles. Rejected: one interface for all of libssh, which would lose who owns and frees what and be a fake of about 30 methods; a package only, where `internal` protects nothing; an interface each for `Poller` and `SshListener`, which mirror the native classes rather than what the reactor needs |
| `checkLibsshBoundary` beside the module | cinterop bindings reach a dependent module, so the compiler alone doesn't stop the app from calling libssh; a probe showed `libssh.ssh_new()` compiling in the app. Test code is left out: `TestClient` is an SSH client of its own |
| The chat server is a module of its own, `chat`, and the root project only puts it together | the root keeps what belongs to the process and the binary: `Main`, the signal handler, and the tests that run the real server. `chatReactor()` builds the `Reactor` with its `Hub` and `Admission` inside the module, so the root sees no part of the chat. Rejected: making the constructors of `Reactor`, `Hub` and `Admission` public for `Main`, which would hand the chat's insides to the root |
| The modules are cut by what they know: `chat` (everything chat), `ssh` (everything SSH), and the root project as the program between them | each module hides one large decision behind a small contract (Ousterhout's deep modules). Rejected: a module for the room alone, whose contract would be nearly as wide as the room; a module for the event loop, which is the program itself; and cutting by technology (a binding, a wrapper, a domain, an app), which would leave the SSH knowledge spread over two modules |
| The program gives `chat` its message limit as a function, and keeps `Inbox` and `TokenBucket` | both are the program's tools, and in `chat`'s contract they would leak scheduling into it. The chat still decides which lines count and when a user floods. Rejected: making them public in `chat` |

## Files involved
- **Module `chat` (`chat/src/nativeMain/kotlin`):** contract `Chat`, `ChatSession`, `Sanitize.kt`, `TerminalText.kt`; internal (`internal/`) `Room`, `ChatEvents.kt`, `LineReader`, `Input.kt`, `Render.kt`, `Utf8Decoder`; `chat/README.md`; its unit tests in `chat/src/nativeTest/kotlin`
- **Root project (`src/nativeMain/kotlin`):** `Main`, `Reactor`, `Login`, `Connection`, `OutputQueue`, `Inbox`, `Admission`, `RateLimit`, `DropReason`, `LogQueue`; their unit tests and the `ssh` fakes in `src/nativeTest/kotlin`
- **Root project, native (`src/nativeMain/kotlin/native`):** `ShutdownSignal`
- **Module `ssh` (`ssh/src/nativeMain/kotlin`):** API `SshServer`, `SshSession`, `SshChannel`; internal `LibSshServer`, `SshListener`, `ActivityWatcher`, `LibSshSession`, `LibSshChannel`
- **Tests of the binary (`src/nativeTest/kotlin`):** `TestServer`, `TestClient`, `TestProcess`, `ProtectionFunctionalTest`, `LifecycleFunctionalTest`, `ChatFunctionalTest`, `screen/`
- **Load run:** `scripts/load.sh`, `src/nativeTest/kotlin/load/`
- **Build and rules:** `build.gradle.kts`, `chat/build.gradle.kts` (`explicitApi()`), `ssh/build.gradle.kts`, `settings.gradle.kts`, `scripts/check.sh`, `.githooks/`, `.claude/agents/test-runner.md`, `CLAUDE.md`
