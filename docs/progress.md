# Handoff notes

State: commit `e26d020`, 2026-11-04.

## Goal of the current task
Put the tests in order and build them up in layers. Whatever isn't covered gets a test, so that after a bug it's quickly clear which change caused it.

## What's done
- **Line mode:** the server refuses the pty, so the client's terminal edits locally and sends whole lines. The echo and the code behind it are gone.
- **Stubs:** `Stub<T>` stores and signals. A libssh callback only stores, and `Reactor` serves the connections that signalled: input first, then events.
- **`doHousekeeping`:** every 500 ms it checks what gives no signal: dropped sockets, deadlines, and output left over from a full window.
- **Drop rules:** `DropReason`, with one log format (`Drop;REASON;IP`).
- **Tests:** 120 tests: 81 unit and 38 functional pass, 1 is ignored. New ones cover reset storms, a full window, `NOT_READING` and SIGINT in separate cases.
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

## Open questions
- **Known bug:** a signal about 1 ms after startup can crash the server (exit code -11). Its test is disabled with `@Ignore`, and the user rejected a C handler.
- **Silent client:** the `NOT_RESPONDING` idea (`ssh_send_keepalive` plus `TCP_INFO`) worked in one trial, but isn't decided.
- **libssh assumption:** it isn't directly proven that `ssh_channel_write` can call back into `onData`.
- **Timing-dependent tests:** the reset storm test catches the old bug in only about 1 of 5 runs. No reliable test protects immediate delivery or the order of EOF.
- **Reactor loop:** the more readable structure the user asked for isn't fully done.

## Next steps
Tests for uncovered behaviour, after approval, in this order:
1. `QUIT_GRACE`
2. refusing a bad banner, password login and `exec`
3. the limit of 256 connections on a running server
4. a stalled stdout

After that: tests for the libssh assumptions (layer 2), then repetition and load (layer 4).

## Files involved
- **Server (`src/nativeMain/kotlin`):** `Reactor`, `Connection`, `Handshake`, `ChatSession`, `Hub`, `Chat`, `Stub`, `LineReader`, `Utf8Decoder`, `DropReason`, `Admission`, `Main`
- **Tests (`src/nativeTest/kotlin`):** `TestServer`, `TestClient`, `TestProcess`, `ProtectionFunctionalTest`, `LifecycleFunctionalTest`, `ChatFunctionalTest`, `StubTest`, `LineReaderTest`, `ChatSessionTest`
- **Build and rules:** `build.gradle.kts`, `scripts/verify.sh`, `CLAUDE.md`
