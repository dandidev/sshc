# Progress

State: commit `86329d6`, 2026-11-04, version `0.1.0`.

This file holds the only task list. A task moves out of it into "What's done" when it's finished. A new item goes in only after the user has decided on it.

## Goal of the current task
Put the tests in order and build them up in layers. Whatever isn't covered gets a test, so that after a bug it's quickly clear which change caused it.

## Tasks by version

### 0.1 (current)
Tests for uncovered behaviour, after approval, in this order:
1. `QUIT_GRACE`
2. Refusing a bad banner, password login and `exec`
3. The limit of 256 connections on a running server
4. A stalled stdout

Then:

5. **Timing-dependent tests:** the reset storm test catches the old bug in only about 1 of 5 runs. No reliable test protects immediate delivery or the order of EOF.
6. **Layer 2, libssh assumptions:** a test for each one. Among them, it isn't directly proven that `ssh_channel_write` can call back into `onData`.
7. **Prompt in a real terminal:** try it with two `ssh -T` clients. The tests only check the bytes the server sends, so clearing a half-typed line is still a hypothesis.
8. **Layer 4, repetition and load:** a version is made only after this has passed.

### 0.2 (next)
- **User events in the log:** log every event of a user's connection, so that the log alone shows what happened to them.
  - **Leaving:** a line when a user quits, closes with EOF, loses the connection or is dropped. Today only a drop is logged.
  - **Refusals:** whatever the server refuses gets a line with its reason. Today `Drop` covers the rules in `DropReason`; a login that fails without a reason leaves no line. Check refused password logins, `exec` and pty requests too.
  - **Telling users apart:** the key fingerprint (SHA256 hash) and the nick identify a user and their connections, so every line about a user carries them once they're known. Before that, as with a refused connection, the line holds the event and the IP.
  - **Linking IP and hash:** the `Connect` line holds the hash, the nick and the IP together, and later lines with a hash leave the IP out. So a failing attempt from an IP can be traced to a user who logged in from it. It's only likely, not proof: users behind one NAT share an IP.
  - **Nick changes:** a line with the old and new nick.
  - **Never logged:** message contents, in line with the rules on secrets. Client text stays sanitized, as `logField` and `Log.write` do today.
  - **Log limit:** `QUEUE_CAPACITY` stays: under an attack the oldest lines may be lost.
- **Reactor loop:** the more readable structure the user asked for isn't fully done.
- **README**
- **LICENSE**

### Not decided yet
These stay here so they don't get lost. They aren't tasks until the user decides on them.
- **Known bug:** a signal about 1 ms after startup can crash the server (exit code -11). Its test is disabled with `@Ignore`, and the user rejected a C handler.
- **Silent client:** the `NOT_RESPONDING` idea (`ssh_send_keepalive` plus `TCP_INFO`) worked in one trial, but isn't decided.

## What's done
- **Line mode:** the server refuses the pty, so the client's terminal edits locally and sends whole lines. The echo and the code behind it are gone.
- **Prompt:** the client sees `nick: ` before their text, after every line it's shown and with the current nick and color.
- **Stubs:** `Stub<T>` stores and signals. A libssh callback only stores, and `Reactor` serves the connections that signalled: input first, then events.
- **`doHousekeeping`:** every 500 ms it checks what gives no signal: dropped sockets, deadlines, and output left over from a full window.
- **Drop rules:** `DropReason`, with one log format (`Drop;REASON;IP`).
- **Tests:** 135 tests: 93 unit and 41 functional pass, 1 is ignored. They cover reset storms, a full window, `NOT_READING` and SIGINT in separate cases.
- **Repeated test runs:** the `repeatFunctionalTest` Gradle task prints only a summary, and the `test-runner` agent runs it with a cheap model.
- **Rules:** `CLAUDE.md` now has working, testing and design rules.

## Decisions and why
| Decision | Why |
|---|---|
| Line mode without a pty | waking the server for every key is needless load, and chat messages are short |
| No custom client | not worth maintaining; the price is the `PTY allocation request failed` warning and a simpler experience |
| Chat runs on one thread (`reactor`), with only a `log` thread beside it | no data races or thread hell; `log` is separate because stdout can block |
| One shared `Stub<T>` on both sides | same behaviour, so both sides evolve together |
| Callbacks don't call chat logic | a callback running during a send caused a crash |
| The Kotlin signal handler stays, no C code | the user's decision; the bug only appears about 1 ms after startup |
| 2 s ramp-up in the idle SIGINT test | that test has no event to wait for; it's the one exception to the `sleep` rule |
| An incoming message clears the current line | no old prompts stay on the screen; the price is that a half-typed text disappears from the screen, though Enter still sends it |

## Files involved
- **Server (`src/nativeMain/kotlin`):** `Reactor`, `Connection`, `Handshake`, `ChatSession`, `Hub`, `Chat`, `Stub`, `LineReader`, `Utf8Decoder`, `DropReason`, `Admission`, `Render`, `Main`
- **Tests (`src/nativeTest/kotlin`):** `TestServer`, `TestClient`, `TestProcess`, `ProtectionFunctionalTest`, `LifecycleFunctionalTest`, `ChatFunctionalTest`, `StubTest`, `LineReaderTest`, `ChatSessionTest`, `RenderTest`
- **Build and rules:** `build.gradle.kts`, `scripts/verify.sh`, `.claude/agents/test-runner.md`, `CLAUDE.md`
