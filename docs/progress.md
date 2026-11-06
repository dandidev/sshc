# Progress

State: commit `86329d6`, 2026-11-04, version `0.1.0`.

This file holds the only task list. A task moves out of it into "What's done" when it's finished. A new item goes in only after the user has decided on it.

## Goal of the current task
Put the tests in order and build them up in layers. Whatever isn't covered gets a test, so that after a bug it's quickly clear which change caused it.

## Tasks by version

### 0.1 (current)
In this order, after approval:

1. **Timing-dependent tests:** the reset storm test catches the old bug in only about 1 of 5 runs. No reliable test protects immediate delivery or the order of EOF.
2. **Layer 2, libssh assumptions:** a test for each one. Among them, it isn't directly proven that `ssh_channel_write` can call back into `onData`.
3. **Prompt in a real terminal:** try it with two `ssh -T` clients, at the bottom of the screen too. The tests only check the bytes the server sends. Moving the typed line down was tried in a terminal with `bash`'s `read`, not yet with the server.
4. **Nick spoofing:** `isDisplayable` lets zero-width characters through. So `alice` plus U+200B would count as a different nick that looks the same, and U+200B plus `* text` would get past the removal of the leading `*` and could look like a server notice. Found by reading the code, not reproduced yet.
5. **Layer 4, repetition and load:** a version is made only after this has passed. A realistic chat run exists (`scripts/load.sh`); still open: which runs count as passing, and a load test with many users.
6. **Long incoming messages:** a message that takes more than one row on the receiver's screen writes over the line they are typing, because only one line is inserted above it. Seen with two `ssh -T` clients.
   - **Design (proposed, not approved yet):**
     - **Width:** 80 columns until the user sets one, for this connection only. `/width <columns>` sets it, from 20 to 500; another value gets `* usage: /width [columns]`.
     - **Asking the terminal:** `/width` alone shows `* press Enter to send your terminal size` and sends `ESC 7 ESC[999C ESC[6n ESC 8`. The terminal answers `ESC[row;columnR` as if typed, so the user sees it and sends it with Enter. `LineReader` drops the ESC, so the server looks for `[row;columnR` at the start of the next line only: it sets the width and treats the rest as a normal line. Without an answer: `* your terminal didn't send its size, try /width <columns>`, and the line is handled as usual. The server can't press Enter for the user: its output only reaches the screen.
     - **Wrapping:** incoming events are wrapped at word boundaries to the receiver's width, a longer word is cut, colors don't count, every character counts as one column. As many lines are inserted above the typed line as the wrapping gives.
     - **Code, no new class:** `ParsedLine.Width(columns)` and `ParsedLine.AskWidth` in `Input.kt`; `ChatSession` keeps the width and whether an answer is awaited; `wrapToWidth` and the query in `Render.kt`. `/width` counts against the message limit like `/nick`. `/help` lists it, with Ctrl-R to redraw the typed line.
     - **Simplest alternative:** only `/width <columns>`. The user also wants the terminal to be asked.
     - **Rejected:** asking the terminal without a command, since its answer would show up in the middle of the typed line; the width from `pty-req` or `SetEnv`.
     - **Left out:** characters two columns wide (CJK, most emoji); a typed line that wraps itself, which needs its own discussion later.
     - **Tests:** unit tests for `parseLine`, `wrapToWidth` and `ChatSession` step by step; functional tests for `/width 40` with a long message, and for `/width` with a simulated answer.
7. **A typed line longer than one row:** when a message arrives, it lands between the rows of the typed text, because the server can't know how many rows that text takes: the client's terminal holds it until Enter. Ctrl-R redraws it by hand. No terminal code moves a whole wrapped line.
   - **What was tried, without code:** putting messages below the typed text works, but typing on writes over them; a split screen with a scroll region keeps the typed text whole, but erasing stops at its last row, it needs the screen size, and a dropped connection leaves the terminal split. With `rlwrap -A ssh -T`, the old output (clear the line, the message, a new prompt) is right: `rlwrap` holds the typed text and redraws it after each output, however long. With today's output it loses the prompt, because nothing in it ends with a line feed.
   - **Design (proposed, not approved yet):**
     - **Two output modes:** the default for a plain `ssh -T`, as today: messages go above the typed line, with the width of item 6. `/redraw on` switches to the one for `rlwrap`: clear the line, write the messages, then a new prompt, as before `698b482`. `/redraw off` switches back. The server can't see which client it talks to, so the user chooses.
     - **For this connection only:** a new connection starts with redraw off.
     - **Replies:** `* redraw on` and `* redraw off`; anything else gets `* usage: /redraw on|off`. It counts against the message limit like `/nick`. `/width` is still accepted with redraw on, and matters once it's off again.
     - **Help:** `/help` lists `/redraw on|off` with the command to use with it: `rlwrap -A ssh -T -p <port> <name>@<host>`.
     - **Code, no new class:** `ParsedLine.Redraw(isOn)` in `Input.kt`; `ChatSession` keeps the mode and chooses the output in `deliver`.
     - **Rejected for now:** remembering the mode by the key's fingerprint, which needs a new bounded store; setting it with `SetEnv`, which needs the server to accept an `env` request.
     - **Not tried yet:** a long incoming message with `rlwrap`.
     - **Tests:** unit tests for `parseLine` and for `ChatSession` delivering in both modes; a functional test that `/redraw on` gives the clear-and-prompt output over real SSH.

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
    - **Nick changes:** `Hub` gets a constructor lambda and reports only real renames. It doesn't see `LogQueue`.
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
    - **Tests:** unit tests for the format of each event, for `Hub` reporting only real renames (not a taken or unchanged nick), and for `ChatSession` telling `/quit` from EOF. Functional tests against the real log: quit, EOF, a vanished client, shutdown, the final nick in `Connect`, a dropped user's hash, and one `Refused` line for many password attempts. The existing checks of `Drop;NOT_READING` and `Drop;FLOODING` move to the new format.
- **Ban command:** a `ban` command on the server side. What it bans and how it's given are still to be decided.
- **Code structure:** refactor the structure of the code and form packages.
- **Reactor loop:** the more readable structure the user asked for isn't fully done.
- **README:** in English and short, linking to the other documents instead of repeating them. Outline:
  - **Intro:** what the program is, a hobby project, practice with Claude Code, and its state: not a finished version, so not for production use yet.
  - **Quick start:** requirements (`linuxX64`, libssh on the system), build, creating a host key, starting the server.
  - **Connecting:** the `ssh -T` command, why `-T` (`PTY allocation request failed`), the need for a public key, and the chat commands (`/nick`, `/color`, `/help`, `/quit`). Optionally a terminal example or screenshot of a chat.
  - **Development:** the tools and technologies, running the tests (`./scripts/verify.sh`, `./gradlew functionalTest`), and links to `docs/parameters.md`, `docs/progress.md` and `CLAUDE.md`.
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
  - `Connection`, `Login`, `Reactor` and `SshListener` have no unit tests, only functional ones.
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
- **Load run:** `scripts/load.sh` starts a release server and a room of 20 bots that join at random in the first 2 minutes and say the lines of Toldi in turn, a message every 1–5 s, with a few talkers, many occasional users and some readers. A person can join from 127.0.0.1 with `ssh -T`. A line each second shows the bots, messages, latency, and the server's CPU and memory; at the end or on Ctrl-C the bots leave, the server stops, and `report.html` shows charts. Two 20-minute runs, with 20 and 60 users, were clean: every message reached everyone, p95 latency 2.7 and 6.9 ms, server memory flat at 17 and 19 MiB. How to run it and the saved results: [load-run.md](load-run.md).
- **Line mode:** the server refuses the pty, so the client's terminal edits locally and sends whole lines. The echo and the code behind it are gone.
- **Prompt:** the client sees `nick: ` before their text, after the welcome and after every Enter, with the current nick and color.
- **Typed line kept:** an incoming message goes above the line being typed, which moves down unchanged. Before, the server cleared it: the text vanished from the screen but stayed in the client's terminal, so erasing it ate the new prompt.
- **Inboxes:** `Inbox<T>` stores and signals. A libssh callback only stores, and `Reactor` serves the connections that signalled: input first, then events.
- **`doHousekeeping`:** every 500 ms it checks what gives no signal: dropped sockets, deadlines, and output left over from a full window.
- **Drop rules:** `DropReason`, with one log format (`Drop;REASON;IP`).
- **Tests:** 191 tests: 131 unit and 60 functional, all passing. They cover reset storms, a full window, `NOT_READING`, a stalled stdout, SIGINT, `QUIT_GRACE`, the connection limit and refused logins and `exec` in separate cases.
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
| An incoming message goes above the typed line instead of clearing it | the client's terminal holds the line, so clearing it only hid it, and redrawing it would need keystrokes. The price: the server doesn't know the screen width, so a message or typed text longer than a row overwrites part of the typed line |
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

## Files involved
- **Server (`src/nativeMain/kotlin`):** `Reactor`, `Connection`, `Login`, `ChatSession`, `Hub`, `Chat`, `Inbox`, `LineReader`, `Utf8Decoder`, `DropReason`, `Admission`, `Render`, `Main`
- **Tests (`src/nativeTest/kotlin`):** `TestServer`, `TestClient`, `TestProcess`, `ProtectionFunctionalTest`, `LifecycleFunctionalTest`, `ChatFunctionalTest`, `InboxTest`, `LineReaderTest`, `ChatSessionTest`, `RenderTest`
- **Load run:** `scripts/load.sh`, `src/nativeTest/kotlin/load/`
- **Build and rules:** `build.gradle.kts`, `scripts/verify.sh`, `.claude/agents/test-runner.md`, `CLAUDE.md`
