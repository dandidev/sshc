# Parameters

The values you can set or tune in sshc: command-line arguments, Gradle properties, and the server's limits and timeouts.

**How to read the Range column**
- **Enforced** is what the code or the system actually checks. Most values are compile-time constants, so changing one means changing the source and rebuilding.
- **Recommended (estimate)** is a judgment, not a measurement. No range has been measured yet, so test a change before relying on it.

Left out on purpose: internal technical constants that aren't worth tuning, such as `READ_BUFFER_BYTES`, `SHORT_FINGERPRINT_LENGTH`, `MAX_ARGUMENTS`, exit codes and bit masks.

## Command line
`sshc.kexe [port] [hostkey-file] [max-connections]`

A bad `max-connections` value, or too many arguments, print the usage and exit with 2.

| Parameter | Value | Meaning | Used in | Range |
|---|---|---|---|---|
| `port` (`Main.kt`) | Default: 2222 | TCP port the server listens on. | Startup: `SshAcceptor.tryStartListening` | Enforced: not checked by the server; if binding fails, it exits with 1. Recommended (estimate): 1024 – 65535, because lower ports need extra privileges |
| `hostkey-file` (`Main.kt`) | Default: `hostkey` | Path of the server's private host key, which clients use to verify the server. | Startup: `SshAcceptor.tryStartListening` | Enforced: a key that can't be loaded makes the server exit with 1. Must be an existing, readable key file |
| `max-connections` (`Main.kt`) | Default: 256 (`DEFAULT_MAX_CONNECTIONS`, `Main.kt`) | Most connections on the server, logins in progress included. Above this, new ones are dropped with `TOO_MANY_CONNECTIONS`. | `startSshServer` → `ConnectionTable` | Enforced: must be an integer of at least 1. Recommended (estimate): 16 – 1024, and below the process's open file limit |

## Gradle
`./gradlew repeatFunctionalTest -Pruns=<count> '-Pfilter=<pattern>'`

| Parameter | Value | Meaning | Used in | Range |
|---|---|---|---|---|
| `runs` (`build.gradle.kts`) | Default: 10 (`defaultRepeatRuns`) | How many times the tests run. | Repeating tests: `repeatFunctionalTest` | Enforced: must be an integer of at least 1, otherwise the task fails. Recommended (estimate): 1 – 100; the `test-runner` agent has a 10-minute limit |
| `filter` (`build.gradle.kts`) | Default: `*FunctionalTest*` | Which tests run, as a `--ktest_filter` pattern. It can also match unit tests, so include the class name. | Repeating tests: `repeatFunctionalTest` | Enforced: a pattern that matches no test counts as a failed run |

## Load run
`./scripts/load.sh [--scenario chat] [--max-present 150] [--users 20] [--duration 20m] [--join-window 2m] [--min-gap 1s] [--max-gap 5s] [--seed 1] [--settle-before 2m] [--settle-after 2m] [--stay infinite] [--away 30s] [--abrupt 0]`

Each run starts a fresh server with `max-connections` set to the bots and 5 spare connections, for the people who join from 127.0.0.1. The server's other limits stay as they are.

| Parameter | Value | Meaning | Used in | Range |
|---|---|---|---|---|
| `--users` (`LoadConfig.kt`) | Default: 20 | Bots in the room: 15% talk a lot and write 60% of the messages (`TALKER_MESSAGE_SHARE`), 25% only read, the rest write now and then. They connect from 127.0.0.2 on, at most `BOTS_PER_SOURCE` (16) from each address. | `LoadConfig.roleOf`, `LoadConfig.sourceOf` | Enforced: 2 – 4048 (16 bots on each of 253 addresses) |
| `--settle-before` (`LoadConfig.kt`) | Default: 2 min | How long the server runs with no bots before the first one joins: what it holds then is the base for the check of what it gives back. The duration starts after it. | `LoadRunner.run`, `chatScenario` (`persona/Personas.kt`) | Enforced: not negative; 0 turns the check off |
| `--settle-after` (`LoadConfig.kt`) | Default: 2 min | How long the server runs on after the last bot has quit, with a row each second. It must be longer than the server's quit grace of 2 s, or the check measures the sockets still closing. | `LoadRunner.settleAfterQuits` | Enforced: not negative; 0 turns the check off |
| `--stay` (`LoadConfig.kt`) | Default: infinite | About how long a bot stays before it leaves and comes back, from half to one and a half times this; with the default nobody leaves before the end. Every kind of bot comes and goes. | `visitsOf` (`persona/Visits.kt`) | Enforced: positive |
| `--away` (`LoadConfig.kt`) | Default: 30 s | About how long a bot that has left stays away, in the same way. | `visitsOf` | Enforced: positive |
| `--abrupt` (`LoadConfig.kt`) | Default: 0 | The share of the leaves in the middle of the run that are a crash or a reset instead of a quit; the last leave is always a quit. | `visitsOf` | Enforced: between 0 and 1 |
| `--duration` (`LoadConfig.kt`) | Default: 20 min | The chat: joining included, the two waits not. | `LoadRunner.run` | Enforced: must be positive and longer than the join window |
| `--join-window` (`LoadConfig.kt`) | Default: 2 min | Each bot joins at a random moment within this time from the start. | `chatScenario` (`persona/Personas.kt`) | Enforced: not negative, and shorter than the duration |
| `--min-gap`, `--max-gap` (`LoadConfig.kt`) | Default: 1 s and 5 s | The pause between two messages in the room, at random in between. | `chatScenario`, `Rhythm` (`persona/`) | Enforced: positive and in order, and slow enough that no talker goes over `MESSAGES_PER_SECOND` |
| `--seed` (`LoadConfig.kt`) | Default: 1 | What the random joins, pauses and speakers derive from, so that a run can be repeated. | `chatScenario` | Enforced: an integer |
| `--scenario` (`LoadMain.kt`) | Default: `chat` | Which scenario the run plays, by name: `chat` (the bots of the options below, as before), `crowd` (a crowd that comes and goes as in a real chat, see `--max-present`) or `waves` (all bots join within the join window, talk as their role does, and quit together after the `--stay`; after the `--away` they join again, and so on, as many waves as the `--duration` holds, the last one staying to the end of the run, to see whether the server is back where it was in each valley and in the end). A wave and its valley take the join window, the stay and the time away; `waves` needs `--stay` and a `--duration` for at least two waves (the time of one wave and valley, plus the join window and 10 s); it ignores `--abrupt`. | `SCENARIOS` (`persona/Scenarios.kt`) | Enforced: one of the names in `SCENARIOS`, else the usage and exit 2 |
| `--max-present` (`LoadConfig.kt`) | Default: 150 | The most bots present at once in the `crowd` scenario, which plans its visits to keep within it; at most the number of bots. The scenario plans how many are present along a curve (a fill in the first 18th of the run, a slow drift between 27% and 73% of this, three surges of 27% more, an emptying in the last 12th: for 3 hours, 10 and 15 minutes and 40 and 110 of 150), makes the visits fit it, and gives each bot a life of its own: visits of random length (from the tenth of `--stay`, the longest visit, to `--stay`, most of them short), as often as that bot usually comes (regular, usual and occasional users, who come to a share of 5, 2 and 1), at least `--away` between two visits (and, after a crash or a reset, the server's grace besides), a share of `--abrupt` of the leaves a crash or a reset, the last of each bot a quit. No visit waits for another to end. Needs `--stay`; the rate of messages is that of `--min-gap` and `--max-gap` for all the bots present, so with 300 bots `200ms` and `300ms` make about 2 messages a second at 150 present. | `crowdVisits` (`persona/CrowdVisits.kt`), `crowd` (`persona/Crowd.kt`) | Enforced: at least 1 |
| `MIN_WRITE_INTERVAL` (`LoadConfig.kt`, not an option) | 1.25 s | The least time between two messages of one bot: `WRITE_INTERVAL_MARGIN` (1.25) over the server's `MESSAGES_PER_SECOND`. The server takes a burst of 8 and then one a second from one user; during the joins few bots are present, and without this the first talkers would have been made to write more, and been refused. | `Rhythm`, `WritePacer` (`persona/`, `client/`) | Enforced: derived from the server's limit. Recommended: not below the limit's interval |
| `SSHC_LOAD_PORT` (`scripts/load.sh`) | Default: 22222 | Port of the server in the run. | `scripts/load.sh` | Enforced: not checked; if binding fails, the script stops |
| `SSHC_SERVER_BINARY` (`scripts/load.sh`) | Default: the release build | A server built earlier, to run instead of building one. | `scripts/load.sh` | Enforced: not checked |
| `SSHC_SERVER_CPUS`, `SSHC_GENERATOR_CPUS` (`scripts/load.sh`) | Default: none | The CPUs to keep the server and the bots on, as `taskset -c` takes them, so that the bots don't take the server's CPU. | `scripts/load.sh` | Enforced: `taskset` refuses a bad list. Recommended: the server on a CPU whose hyperthreading twin stays free |
| `SPARE_CONNECTIONS` (`LoadConfig.kt`) | 5 | ConnectionTable left for people besides the bots. | `LoadConfig.maxConnections` | Enforced: none |
| `DRAIN` (`LoadRunner.kt`) | 5 s | How long after the end of the chat the bots wait, before they quit, for the messages still on their way: they quit as soon as everything has arrived. What arrives after they have quit is counted apart (`not arrived because the bot left`), not as missing. | `LoadRunner.mayQuit` | Enforced: none. Recommended (estimate): above the highest latency measured |
| `QUIT_WAIT` (`client/SimulatedClient.kt`) | 3 s | Time a bot gets to see the connection close after its quit before the generator gives up on it. | `SimulatedClient`, `LoadRunner.quitAll` | Enforced: none. Must be above the server's `QUIT_GRACE` |

## Accepting connections

The limits per IP address are the firewall's: [nftables.md](nftables.md).

| Parameter | Value | Meaning | Used in | Range |
|---|---|---|---|---|
| `LISTEN_BACKLOG` (`SshAcceptor.kt`) | 512 | ConnectionTable that can wait for the reactor to accept them. | Startup: `SshAcceptor.tryStartListening` | Enforced: the kernel caps it at `net.core.somaxconn`. Recommended (estimate): 128 – 4096 |

## Login

| Parameter | Value | Meaning | Used in | Range |
|---|---|---|---|---|
| `LOGIN_TIMEOUT` (`PendingLogin.kt`) | 60 s | Time allowed to finish logging in, including typing a key passphrase. After this, the client is dropped with `LOGIN_TIMEOUT`. | Login: `PendingLogin.step` | Enforced: none. Recommended (estimate): 20 – 120 s |
| `MAX_AUTH_REQUESTS` (`PendingLogin.kt`) | 20 | Requests to authenticate allowed in one login, of any kind (public key, password, `none`), as OpenSSH's `MaxAuthTries` counts them. Above this, the client is dropped with `TOO_MANY_AUTH_REQUESTS`. Each signed request costs a signature check on the reactor thread. | Login: `PendingLogin.authenticate` | Enforced: none. Recommended (estimate): 6 – 50; a client with many keys tries each one |
| `MAX_REQUESTS_PER_STEP` (`PendingLogin.kt`) | 16 | Requests handled for one login in one step, once each reactor round, so that one client can't hold up the reactor. The rest wait for the next round. | Login: `PendingLogin.step` | Enforced: none. Recommended (estimate): 4 – 64 |

## Chat

| Parameter | Value | Meaning | Used in | Range |
|---|---|---|---|---|
| `MAIN_ROOM_HISTORY_MESSAGES` (`Chat.kt`) | 20 | The last messages `#main` keeps, and shows to whoever joins, after the welcome. The oldest is dropped for a new one. It is the room's own parameter, given where `#main` is made. | Saying and joining: `Room.say`, `Room.join` | Enforced: none. Recommended (estimate): 10 – 200 |
| `MESSAGE_BURST` (`FloodGuard.kt`) | 8 | Messages and `/nick` or `/color` commands a user can send at once. When they run out, the user gets `too many messages`. | Handling input: `Visit.withinMessageLimit` → `FloodGuard.check` | Enforced: none. Recommended (estimate): 3 – 20 |
| `MESSAGES_PER_SECOND` (`FloodGuard.kt`) | 1.0 | How fast a user regains messages. | Handling input: `Visit.withinMessageLimit` → `FloodGuard.check` | Enforced: none. Recommended (estimate): 0.5 – 5 |
| `MAX_REFUSED_IN_A_ROW` (`FloodGuard.kt`) | 100 | Refused messages in a row before the user is dropped with `FLOODING`. | Handling input: `Visit.withinMessageLimit` → `FloodGuard.check` | Enforced: none. Recommended (estimate): 20 – 500 |
| `MAX_TRACKED_KEYS` (`FloodGuard.kt`) | 4096 | Most keys the message limit remembers. When full, it forgets those whose allowance is full again, or all of them if there are none. | Handling input: `FloodGuard.check` | Enforced: none. Recommended (estimate): 1024 – 65536 |
| `MAX_LINE_LENGTH` (`LineReader.kt`) | 1024 characters | Longest line kept. Whatever goes over it is discarded without notice. | Handling input: `LineReader.read` | Enforced: none. Recommended (estimate): 256 – 4096 characters |
| `DEFAULT_WIDTH` (`Terminal.kt`) | 80 columns | The screen width a user's incoming messages are wrapped to until they set one with `/width`. | Delivering: `Terminal.show` → `wrapToWidth` | Enforced: none. Recommended (estimate): 80, the width most terminals open with |
| `MIN_WIDTH`, `MAX_WIDTH` (`Terminal.kt`) | 1 and 10 000 columns | The widths `/width` accepts; a terminal's own answer is clamped to them. A narrow width only costs that user more rows. | `/width`: `Terminal.handleWidth`, `Terminal.acceptWidthAnswer` | Enforced: none. The upper limit only guards the parsing |
| `MAX_PARAMETER_CHARS` (`EscapeFilter.kt`) | 16 characters | Longest parameter part of a terminal code that can still be a cursor position report. A longer one is swallowed and ignored. | Handling input: `EscapeFilter.tryPassChar` | Enforced: none. Must hold two numbers up to `MAX_WIDTH` and a `;` |
| `MAX_NICK_LENGTH` (`NickPolicy.kt`) | 24 characters | Longest nick, an emoji counting as one. A longer name is refused. | Joining and `/nick`: `NickPolicy.isAllowed` | Enforced: none. Recommended (estimate): 8 – 32 characters |

## Connection buffers and closing

| Parameter | Value | Meaning | Used in | Range |
|---|---|---|---|---|
| `MAX_QUEUED_OUTPUT_BYTES` (`ClientConnection.kt`) | 256 KiB | Most output kept for a client that isn't reading. Above this, the client is dropped with `NOT_READING`. The client's own window, which it chooses (2 MiB for the libssh test client), fills first and isn't counted, so such a client is dropped only after about the window plus this. Counting the window too would drop healthy clients, see [progress.md](progress.md). | Sending output: `LibSshConnection.send`, every reactor round the client is served | Enforced: none. Recommended (estimate): 64 KiB – 1 MiB; at 1 MiB and 256 connections (`max-connections`), this can reach about 256 MiB in total |
| `MAX_INPUT_BYTES` (`LibSshConnection.kt`) | 64 KiB | Most client input waiting for the reactor. Above this, the client is dropped with `INPUT_OVERFLOW`. | Receiving input: `LibSshConnection.onData` | Enforced: none. Recommended (estimate): 16 – 256 KiB |
| `QUIT_GRACE` (`LibSshConnection.kt`) | 2 s | Time a client that quit gets to close the connection itself, before the server closes it. | Closing: `LibSshConnection.closeGracefully`, `LibSshConnection.isDisconnected` | Enforced: none. Recommended (estimate): 1 – 10 s |
| `WAKE_SLACK` (`ConnectionTable.kt`) | 250 ms | How much later than its time a deadline may be dealt with: the server's wait ends this long after the earliest deadline, and deadlines within it of one another share the wake, so a login's limit and a quit's grace may be handled up to this late, never early. Larger means fewer wakes when many deadlines are close; smaller means they are handled nearer their time. | The server's wait: `ConnectionTable.shortenedTimeoutMs` | Enforced: none. Recommended (estimate): 50 – 1000 ms |

## Noticing a vanished client
Together these notice a vanished peer in about 90 seconds, whether the link is idle or not: 60 + 3 × 10 s, and the same limit for unacknowledged data. Change them together. If setting one fails, the session still works, but detection is slower. `SshAcceptorTest` reads all five from a real accepted connection, so a change of a value or of the call fails a test; what the kernel then does to a peer that is really gone can't be tried without cutting a network.

| Parameter | Value | Meaning | Used in | Range |
|---|---|---|---|---|
| `KEEPALIVE_IDLE_SECONDS` (`SshAcceptor.kt`) | 60 s | Idle time before the kernel starts checking the peer (`TCP_KEEPIDLE`). | Accepting: `SshAcceptor.enableKeepalive` | Enforced: the kernel's limits. Recommended (estimate): 30 – 300 s |
| `KEEPALIVE_INTERVAL_SECONDS` (`SshAcceptor.kt`) | 10 s | Time between checks (`TCP_KEEPINTVL`). | Accepting: `SshAcceptor.enableKeepalive` | Enforced: the kernel's limits. Recommended (estimate): 5 – 30 s |
| `KEEPALIVE_PROBES` (`SshAcceptor.kt`) | 3 | Unanswered checks before the socket fails (`TCP_KEEPCNT`). | Accepting: `SshAcceptor.enableKeepalive` | Enforced: the kernel's limits. Recommended (estimate): 3 – 9 |
| `UNACKED_DATA_TIMEOUT_MS` (`SshAcceptor.kt`) | 90 000 ms | How long sent data can stay unacknowledged before the socket fails (`TCP_USER_TIMEOUT`). | Accepting: `SshAcceptor.enableKeepalive` | Enforced: none. Recommended (estimate): 30 000 – 300 000 ms |

## Log

| Parameter | Value | Meaning | Used in | Range |
|---|---|---|---|---|
| `QUEUE_CAPACITY` (`LogQueue.kt`) | 1024 lines | Most log lines waiting to be written. If stdout stalls and the queue is full, the oldest are dropped. | Logging: `LogQueue.queue` | Enforced: none. Recommended (estimate): 256 – 8192 lines |
| `LOG_FLUSH_TIMEOUT` (`LogOutput.kt`) | 1 s | Time the log gets to finish writing at shutdown, so a stalled stdout can't block the exit. | Shutdown: `LogOutput.stop` | Enforced: none. Recommended (estimate): 0.5 – 5 s |
