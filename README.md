# sshc

A public chat server you join with a plain `ssh` command, written in Kotlin/Native on top of libssh.

It is also a place to learn [Claude Code](https://claude.com/claude-code), with the weight on design: the interesting part is not producing code, but agreeing on what it should look like before it exists, and keeping it understandable while it changes.

## Goals

- A working chat server that is safe to leave open to anyone.
- Designing it together with Claude Code.
- *Planned:* a cluster of servers kept in step by the Raft protocol ([plan](docs/plan.md)).
- *Planned:* the Homa protocol.

## Quick start

You need Linux x86_64, a JDK (tested with 21), libssh with its headers (tested with 0.12.2) and OpenSSH.

```sh
./gradlew linkStandaloneReleaseExecutableNative
ssh-keygen -t ed25519 -N '' -f hostkey
./build/bin/native/standaloneReleaseExecutable/sshclub-standalone.kexe 2222 hostkey
```

The arguments are `[port] [hostkey-file] [max-connections]`; the defaults are `2222`, `./hostkey` and `256`. The build makes two programs: `sshclub-standalone`, a club in memory with no Raft in it, and `sshclub-node` (`./gradlew linkNodeReleaseExecutableNative`), one node of a cluster, which takes `--cluster-config cluster-config-file --node-config node-config-file` as its last arguments; the files are described in `docs/parameters.md`.

To run it on a Raspberry Pi 3, `scripts/arm64-images.sh` makes the images: [docs/running.md](docs/running.md).

Join from another terminal. Your user name becomes your nick, and you need an SSH key: passwords are refused.

```sh
ssh -T -p 2222 alice@localhost
```

For line editing and history, join through `rlwrap`, then type `/rlwrap on`:

```sh
rlwrap -A ssh -T -p 2222 alice@localhost
```

### In the chat

| Type | Does |
|---|---|
| `/help` | lists the commands |
| `/nick <name>` | changes your nick |
| `/color <name>` | changes your color; `random` picks one |
| `/width [columns]` | wraps messages at that width; alone, asks your terminal, then press Enter |
| `/rlwrap on\|off` | on only if you joined with `rlwrap` |
| `/quit` | leaves, as Ctrl-C and Ctrl-D do |
| `//text` | sends a message that starts with `/` |
| Ctrl-R | shows again what you are typing |

You can send 8 lines at once, then one a second.

## Running it in public

**Logging.** The server writes one line per event to standard output: time, level, address, key fingerprint, nick, event and message. Chat messages, passwords and keys are never logged. Append the output to a file and let `logrotate` rotate it:

```sh
sshclub-standalone.kexe 2222 hostkey >> /var/log/sshc/sshc.log
```

```
/var/log/sshc/sshc.log {
    daily
    rotate 14
    compress
    missingok
    notifempty
    copytruncate
}
```

**Firewall.** The server limits only the total number of connections. Limit each IP address with the firewall; [docs/running.md](docs/running.md#firewall-without-docker) has ready rules: at most 16 open connections, and 20 new ones at once, then one every 5 seconds.

## Tests

```sh
./gradlew installGitHooks   # once per clone
./gradlew quickCheck        # unit tests and checks
./gradlew fullCheck         # plus functional and screen tests (tmux, rlwrap, ssh, ssh-keygen)
```

- Unit tests check the logic, with fakes in place of the network.
- libssh behaviour tests pin down what the design assumes about the library, over real loopback connections.
- Functional tests drive the real server binary with SSH clients.
- Screen tests run `ssh` in a real terminal (`tmux`) and check what a person sees.
- The load run is started by hand.

More in [docs/testing.md](docs/testing.md).

## Load tests

```sh
./scripts/load.sh --users 100 --duration 5m
```

It starts a fresh release server and a room of chatting bots, and writes `build/reports/load/<time>/report.html`. Exit code 0 means that every message arrived and the server gave back its files and threads. You can join the room while it runs.

A saved run with 100 bots (2026-11-26, [data](docs/load-results/2026-11-26-100-users-api-objects)):

![Load run report: eight charts of a run with 100 bots](docs/images/load-run.png)

| Chart | How to read it |
|---|---|
| **Bots in the room** | The ramp, the plateau and the leave. A dip on the plateau means someone lost their connection. |
| **Messages per minute** | This is the load; read the other charts against it. It covers the minute before, so it rises and falls with a delay. |
| **Latency** | p50 is the usual delivery, p95 the slow tail. A line that keeps climbing under a steady load matters more than any single value. |
| **Server CPU** | 100 % is one core. The two lines run together because the work is on one thread, so that thread's distance from 100 % is the headroom. |
| **Server memory** | It grows with the connections and doesn't all come back: the allocator keeps pages. A steady climb on the plateau would point to a leak. |
| **Server wakeups** | The stretch before the bots join is the idle baseline. Preemptions show that something else wanted the CPU. |
| **Server files and threads** | About one file per connection, and a flat number of threads. Files must return to where they started. |
| **Generator CPU** | The bots run on the same machine. If they use much of it, the latency measures them too. |

This run was made with the allocator's earlier page size; today's build uses less memory ([docs/load-run.md](docs/load-run.md)).

## More

- [How it works](docs/how-it-works.md)
- [Chat commands](docs/commands.md)
- [Limits and parameters](docs/parameters.md)
- [Tasks](docs/progress.md)

## License

GNU General Public License, version 3 only ([LICENSE](LICENSE)).
