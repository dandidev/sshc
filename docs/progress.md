# Progress

State: 2026-11-26, version `0.1.0` tagged `v0.1.0` on `main`; since then the structure was simplified (#60), every module renamed (#61 to #63) and the log given a module of its own, which `ssh` and the program call where something happens; its lines are now columns (time, level, address, fingerprint, nick, event, message), and an exception nobody catches is logged before the server exits. The `ssh` module keeps its own deadlines, a login's limit and a quit's grace, and shortens the loop's wait to them, so the program no longer schedules wakes for it; and it reports what happened to each client as events (`SshServer.awaitEvents`), sending the queued output itself, so the program no longer asks a connection for its state; the libssh rules of reading before joining the shared wait and of polling before a write live in the session and the channel. What was done before is in the git log and the pull requests.

This file holds the only task list. A finished task leaves it; a new item goes in only after the user has decided on it.

## Tasks

### 0.2
- **Missing tests:** functional tests for the drops of a client that does not read (`NOT_READING`, in the log too) and of a login that takes too long (`LOGIN_TIMEOUT`); put off on 2026-11-25, as they would add about 1.5 minutes to `fullCheck` (the login limit is 60 s, and filling a reader's window takes 100 to 200 senders).
- **Ban command:** what it bans and how it is given are still to be decided.
- **README:** comes after the log task and is talked through before the Raft work starts; in English and short, linking to the other documents: what the program is and its state (not for production), quick start (libssh, build, host key, start), connecting (`ssh -T`, a public key, the commands), development (tests, `docs/`, `CLAUDE.md`), security (public, any key, hostile clients, what is logged), license.
- **LICENSE**

### Later
- **A better way of testing (to be planned):** the layers grew task by task (1 logic, 2 libssh behaviour, 3 the real binary, 4 repetition and load); the user wants them redesigned from what is expected of them today. It starts with a plan from `CLAUDE.md` (Tests) and [testing.md](testing.md), with an "open for later" part; nothing is started.
- **Rooms and Raft:** the target is in [plan.md](plan.md); the design talk is paused.
- **A time limit for the test tasks:** Gradle waits with no limit for a test run that hangs; a limit on `functionalTest`, `screenTest` and the unit tests would end such a run with a failure. Put off on 2026-11-25; first to be checked is whether Gradle's limit ends a run whose leftover process still holds its output.

### Not decided yet
These stay here so they don't get lost. They aren't tasks until the user decides on them.
- **Letters that only look alike:** a Cyrillic а passes for a Latin a, so two nicks can look the same; the nick rule (2026-11-25) takes a name as it is or refuses it, and doesn't judge this.
- **What the poll before each write costs:** the fix for a write that failed an innocent session (see [architecture.md](architecture.md#what-libssh-tells-of-a-lost-connection)) cost about 5 points of CPU and a few milliseconds at 300 bots (measured 2026-11-21, three runs before and after). A cheaper way that keeps the safety, such as one poll before the sends of a round, is to be measured with the layer 2 tests first.
- **A real network in the load run:** loopback has no delay, loss or slow readers; `tc netem` with network namespaces (root needed) could give them, and could measure a connection lost by keepalive.
- **Silent client:** a client that is alive but says nothing; the `NOT_RESPONDING` idea (`ssh_send_keepalive` plus `TCP_INFO`) worked in one trial.
- **Release binary:** `functionalTest` runs only the debug binary.
- **Rekeying:** nothing tests it.
- **Too much input (`INPUT_OVERFLOW`) can't be reached by a client:** measured 2026-11-25 (libssh 0.12.2, loopback), one `ssh_event_dopoll` handed over at most 35 000 bytes, and the program empties a client's input every round, so its 64 KiB limit fills only if two polls come between two rounds; a functional test sending 1 MiB at once was not dropped. Testing it needs a custom SSH client written for it; until then only `VisitEndTest` proves the rule.
- **Log flood:** many `login` or `auth` lines could push useful lines out of the log's queue if stdout is slow; the deployment's file and logrotate keep it fast, the firewall keeps the floods out.
- **Key exchange on the reactor (hypothesis):** an expensive algorithm, such as 8192-bit DH, could hold everyone up while it runs.
- **Bad startup arguments (hypotheses):** the result of `ssh_bind_options_set` isn't checked, so a bad port might fall back to the default; with `max-connections` above the open file limit, a failing `accept` might make the server spin.
- **Moderation beyond a ban:** no ignore or kick.
- **Idle connections:** no idle timeout, so an idle client can hold its place forever.
- **Deployment:** no systemd unit, nothing on running as a non-root user. The log stays on stdout; where it is kept is the deployment's: a file rotated by logrotate (decided 2026-11-25: ready-made tools, not code), so that a monitor or an alert can read every line.
- **CI:** none; the git hooks run the checks.
- **More commands:** for example `/who`.

## Decisions and why
| Decision | Why |
|---|---|
| Line mode without a pty | waking the server for every key is needless load, and chat messages are short |
| No custom client | not worth maintaining; the price is the `PTY allocation request failed` warning and a simpler experience |
| An incoming message goes above the typed line instead of clearing it | the client's terminal holds the line, so clearing it only hid it, and redrawing it would need keystrokes. The price: a typed text longer than a row is split by an incoming message |
| Two output modes, chosen by the user with `/rlwrap` | a plain terminal needs the typed line left alone, `rlwrap` needs it cleared and the prompt drawn again, and the server can't tell them apart |
| The terminal's width is asked with a cursor position report that the user sends with Enter | the answer arrives as if typed, so the server can't take it unseen; asking without a command would put the answer in the middle of a typed line. The price: two Enters, and asking again after resizing |
| What a read gives is a sealed `ReadEvent`, not a chain of filters | the steps work on different types (bytes, characters, lines) in a fixed order, and this is where hostile input arrives, so it should read in one go |
| Chat runs on one thread (`reactor`), with only a `log` thread beside it | no data races; `log` is separate because stdout can block |
| The log keeps a bounded queue and its own thread | a stalled stdout must not stop the chat; under an attack the oldest lines go |
| Callbacks don't call chat logic | a callback running during a send caused a crash |
| The signal handler is in C (`shutdownsignal.def`) and only writes to the pipe | a Kotlin `staticCFunction` enters the runtime on whichever thread gets the signal, and crashed a worker that was still starting |
| The "not reading" limit counts only the server's queue (256 KiB), not the client's window | the client decides when to give the window back (OpenSSH after about 100 KiB, a libssh client at half of its 2 MiB window, measured), so a limit on the window would throw out healthy clients |
| After the login, other SSH requests are discarded without a reply | nothing is kept and no output is added; a reply could pile up for a client that doesn't read |
| libssh gets its own module, `ssh`, and `checkLibsshBoundary` beside it | across a module, `internal` is enforced by the compiler; cinterop bindings still reach a dependent module, which the check stops |
| The modules are cut by what they know: `chat`, `terminal`, `ssh`, and the program between them | each hides one large decision behind a small contract |
| The limits per IP address are the firewall's (nftables); the server keeps only its total, `maxConnections` | the kernel counts per address without code of ours; the total guards the process's open files even without a firewall |
| A lost connection leaves the chat at once; a login with a key already in the chat is refused; a taken nick is refused | simplicity, with one owner for each decision (`Chat` admits, `VisitRegistry.closeIfOver` ends); a silent connection is still noticed in about 90 s by keepalive |
| The `FloodGuard` counts per key | with one user per key, a new login must not reset the limit |
| Internal constants stay next to the code that uses them | a central file would join unrelated topics and widen visibility; [parameters.md](parameters.md) gives the overview |
| Screen tests in tmux, run by `fullCheck` | the faults of the typed line passed every byte-level test; only a real terminal shows them. The price: about 75 s more for each check |
| Tests run by event: Gradle defines the groups, `check.sh` maps an event to a group, git hooks send the events | each part has one job, and a new event or group is one new line or task |
| The load run is a realistic chat, not a stress test, measured from `/proc` by a release generator built from the test code | the user watches it from inside the room; capacity needs a separate run ([load-run.md](load-run.md)) |
