# Parameters

## Command line

`sshc.kexe [port] [hostkey-file] [max-connections]` — defaults 2222, `hostkey`, 256 (at least 1, logins in progress included). A bad value prints the usage (exit 2); a port or key that can't be used ends the server (exit 1).

## Limits

Constants in the source; the ranges are untested.

| Name | Value | File | Meaning |
|---|---|---|---|
| `LISTEN_BACKLOG` | 512 | `SshAcceptor.kt` | connections waiting to be accepted |
| `KEEPALIVE_IDLE_SECONDS`, `_INTERVAL_SECONDS`, `_PROBES` | 60, 10, 3 | `SshAcceptor.kt` | notice a vanished client |
| `UNACKED_DATA_TIMEOUT_MS` | 90 000 | `SshAcceptor.kt` | the same, with data in flight |
| `LOGIN_TIMEOUT` | 60 s | `PendingLogin.kt` | time to log in |
| `MAX_AUTH_REQUESTS` | 20 | `PendingLogin.kt` | authentication requests per login |
| `MAX_REQUESTS_PER_STEP` | 16 | `PendingLogin.kt` | requests per login per round |
| `MAX_INPUT_BYTES` | 64 KiB | `LibSshConnection.kt` | unhandled input before a drop |
| `MAX_QUEUED_OUTPUT_BYTES` | 256 KiB | `LibSshConnection.kt` | unsent output before a drop |
| `QUIT_GRACE` | 2 s | `LibSshConnection.kt` | time to close after a quit |
| `WAKE_SLACK` | 250 ms | `LibSshServer.kt` | how late a deadline may be handled |
| `MESSAGE_BURST`, `MESSAGES_PER_SECOND` | 8, 1.0 | `FloodGuard.kt` | message limit per key |
| `MAX_REFUSED_IN_A_ROW` | 100 | `FloodGuard.kt` | refused lines before a drop |
| `MAX_TRACKED_KEYS` | 4096 | `FloodGuard.kt` | keys the limit remembers |
| `MAIN_ROOM_HISTORY_MESSAGES` | 20 | `Chat.kt` | messages shown to a newcomer |
| `MAX_NICK_LENGTH` | 24 | `ChatApi.kt` | longest nick |
| `MAX_LINE_LENGTH` | 1024 | `LineReader.kt` | longest line |
| `DEFAULT_WIDTH`, `MIN_WIDTH`, `MAX_WIDTH` | 80, 1, 10 000 | `Terminal.kt` | screen width |
| `MAX_PARAMETER_CHARS` | 16 | `EscapeFilter.kt` | longest terminal answer read |
| `QUEUE_CAPACITY` | 1024 | `LogQueue.kt` | waiting log lines |
| `LOG_FLUSH_TIMEOUT` | 1 s | `LogOutput.kt` | time to write out at stop |

Limits per IP address are the firewall's: [nftables.md](nftables.md).

## Gradle

`./gradlew repeatFunctionalTest -Pruns=<count, 10> '-Pfilter=<pattern, *FunctionalTest*>'`; a pattern that matches nothing fails.

## Load run

`./scripts/load.sh [options]`

| Option | Default | Meaning |
|---|---|---|
| `--scenario` | `chat` | `chat`, `waves` (needs `--stay`) or `crowd` (needs `--stay`) |
| `--users` | 20 | bots, 2–4048 |
| `--max-present` | 150 | most bots at once in `crowd` |
| `--duration` | 20m | length of the chat |
| `--join-window` | 2m | joins are spread over it; shorter than the duration |
| `--min-gap`, `--max-gap` | 1s, 5s | pause between messages in the room |
| `--stay`, `--away` | infinite, 30s | how long a bot stays and is away |
| `--abrupt` | 0 | share of leaves that are a crash or reset (0–1) |
| `--seed` | 1 | repeats a run |
| `--settle-before`, `--settle-after` | 2m, 2m | idle time to compare resources; 0 turns it off |

Environment: `SSHC_LOAD_PORT` (22222), `SSHC_SERVER_BINARY`, `SSHC_SERVER_CPUS`, `SSHC_GENERATOR_CPUS`. A bot writes at most once per 1.25 s (`MIN_WRITE_INTERVAL`).
