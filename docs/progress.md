# Progress

State (2026-12-01): `v0.1.0` is tagged; since then `ssh`, `chat` and `screen` each have one way in (`SshServer`, `Chat`, `Screen`), and the program joins them. What is known of text itself is a module of its own (`text`), and the program is grouped into packages that depend one way.

This file holds the only task list. A finished task leaves it; a new one goes in only after the user has decided on it.

## Tasks

### 0.2
- **Missing tests:** functional tests for `NOT_READING` and `LOGIN_TIMEOUT` (they add about 1.5 minutes).
- **Ban command:** to be decided.
- **LICENSE**

### Later
- **The cluster's club split:** `ReplicatedLog` orders the bytes of commands on a majority, `ClubReplica` is the club they change, `ReplicatedClub` is what the house sees.
- **A type for a node's name:** `NodeId` in the module `node`, in place of a bare number in `club`, `link` and the program.
- **One byte writer and reader:** the module `codec`, used by `club` for commands and snapshots and by `raft` for its files and messages, in place of a copy in each; tests pin the bytes, which did not change.
- **Design review fixes:** a command's way to the leader decided in one place, config errors naming the ranges themselves, and three things written twice written once; nothing a person or an operator sees changes. Left out: a type for the node number outside `raft`, a shared module for the byte writer and reader, splitting `ReplicatedClub`.
- **Images for a Raspberry Pi 3:** built (`scripts/arm64-images.sh`, `Dockerfile.arm64`, [docker.md](docker.md)) and tried on an emulated arm64, and the standalone one on a real Pi as a Compose service ([docker.md](docker.md#with-compose)), for now on the local network only; before it is opened to the public, the `iptables` rules for a published port are to be added there (tried between network namespaces, not with Docker). Left out: a compose file for three nodes, a check script, a smaller or a multi-arch image.
- **Two programs:** `sshclub-standalone` and `sshclub-node` from two compilations, one event loop that knows only a `Beat` and a stop request, a cluster config (the same on every node) and a node config (`ClusterConfig`, `NodeConfig`, `--cluster-config`, `--node-config`).
- **A better way of testing,** planned from what is expected of the tests today.
- **Raft:** the `raft` module exists (decisions only, tested in a simulated cluster); the log on disk is built (`RaftStorage`, append-only, one file); the link between nodes is built (`link`, TCP, proved and sealed with a cluster key); the commands have their bytes (`encodeCommand`, versioned); the Raft `Club` is built (`ReplicatedClub`, package `cluster`) and started by `Main` with `--cluster <file>` (`NodeConfig`, `ClusterNode`; three real processes with ten users in a functional test); a node the leader hasn't heard from for 10 s has its users removed everywhere (`NodeLost`), a cut-off node that comes back drops them, and a node with no leader for 10 s drops its users and stops (exit status 4) for Docker to start again; the heartbeat and the 10 s are set in the cluster file (`heartbeat`, `silence`); the code of `raft`, `link` and `cluster` is reviewed against `design-rules.md` and tidied (`Peer` changes its own phase, `SilenceWatch`, `NodeAddress.ofOrNull`, one form of an entry with fixed codes); a snapshot of the club (its users and the last 20 messages) is taken every 5000 entries and the log keeps 1000 before it (`snapshot-every`, `snapshot-keep`), and a node too far behind is sent it; its tests cover a stop between writing the snapshot and cutting the log, a node and a leader started from a snapshot, a damaged InstallSnapshot, the bytes of the snapshot file and of the log header, and what `raft_step` does with a snapshot's memory and time (`behaviour/LibRaftStepSnapshotTest`); its code is reviewed against `design-rules.md` and tidied. **Rooms** next: [plan.md](plan.md).
- **Load run on three nodes:** built (`SSHC_LOAD_NODES=3`, `iostat` of the Raft log's disk, `scripts/compare-runs.sh`); the first run is in [load-run.md](load-run.md#three-nodes): two of the three nodes spun with no bots (fixed: a dialed link socket stayed watched for writing) and a message took about 100 ms, libraft's heartbeat, which is now 50 ms. 100 bots for 20 minutes on three nodes: clean, p50 60 ms against 12 ms on one node, CPU 4.6 % against 0.5 %, the disk's writes 1 ms on average ([load-run.md](load-run.md#three-nodes)).
- **Load run, tidied by the design rules:** the options in one list (`LoadOptions`), the report's columns by name (`REPORT_COLUMNS`), the run's counts in `RunTally`, the config only the options (`RoleMix`, `botSourceOf`, `ServerFit`); its packages depend only downwards (`config`, `model`, `persona` below `load`).
- **The load run only gives load:** the fault program and the named plans are gone; the script starts the nodes, and faults are tested by `FaultFunctionalTest`.
- **Joins given up together:** a node crashed when two joins were given up in one round (the waiting room read the map it was emptying, found by the load run's leader kill); fixed, with a test of two at once and at shutdown.
- **Raft safety in random runs:** 200 seeded runs of the simulated cluster with lost and delayed messages, stopped nodes and cut networks, checked for one leader a term, one order of commands and nothing lost (`RaftSafetyTest`). Next: the same checks on the real binaries with a few users; the load run only gives load, spread over the nodes.
- **Raft on the real binaries:** each kind of fault on three nodes with six bots (`FaultFunctionalTest`), no message twice or out of order, the same history on every node afterwards. Left out: two nodes lost at once, a cut network. Memory after waves of 100 bots rises once and stays, on one server and on three nodes: [load-run.md](load-run.md#memory). The cluster tests pick their ports with `findFreePort` too, below the ports the kernel gives clients, so that no client socket takes one before a node binds it.
- **An idle cluster's CPU:** measured; the heartbeat is most of it: [load-run.md](load-run.md#what-an-idle-cluster-costs). The default of 50 ms is not changed.
- **The link costs nothing to a stranger:** found by reading the code and shown with a keyless client on a node's link port (50 hellos took its link to another node down ten times; 20 connections of 15 MiB took a node from 17 to 511 MiB). Now a connection that hasn't proved the key sends at most 32 bytes at first, takes no old connection's place before its proof, and at most 32 are open: [link/README.md](../link/README.md). Not done: a node that is compromised holds the key and can say it is any node; a restart command lost with its connection (Docker's restart policy).
- **A time limit for the test tasks,** after checking that it ends a hung run.

## Not decided
- Letters that only look alike pass the nick rule.
- The poll before each write cost about 5 points of CPU at 300 bots.
- A load run on a real network (`tc netem`).
- A silent but alive client (`ssh_send_keepalive` with `TCP_INFO` worked once).
- `functionalTest` runs only the debug binary. Rekeying is untested.
- A real client can't reach `INPUT_OVERFLOW` (at most 35 000 bytes arrived per poll).
- A flood of login lines could push useful lines out of the log queue.
- Hypotheses: an expensive key exchange stalls the loop; bad startup arguments aren't checked.
- No ignore, kick, idle timeout, systemd unit, CI or `/who`.
- A node that was behind once wasn't sent the snapshot within 30 s in a functional run (`ClusterFunctionalTest`, before the test waited for a leader that runs); not seen in 20 runs since. Cause unknown; a hypothesis from libraft's source: a lost InstallSnapshot is sent again only after libraft's `install_snapshot_timeout` (30 s) when the leader has taken a newer snapshot meanwhile.
- `LifecycleFunctionalTest` "an exception nobody catches..." failed once after 10 s in a full run, in the same run as another failure; alone and 10 times over it passed. Cause unknown.

## Decisions
| Decision | Why |
|---|---|
| Line mode, no pty, no custom client | no wake per key; nothing to maintain |
| Incoming text goes above the typed line; `/rlwrap` picks the other mode | the client's terminal holds the line |
| The width comes from a cursor report the user sends with Enter | the server can't take it unseen |
| One `reactor` thread, a `log` thread beside it | no locks; stdout can block |
| Callbacks only store | chat logic in a callback crashed |
| The signal handler is C | a Kotlin one crashed a starting thread |
| "Not reading" counts the server's queue, not the window | a window limit would drop healthy clients |
| `ssh` and `chat` each are a public interface with a factory, given to the program's classes through the constructor | one way in, which tests, and later Raft, replace or wrap without a seam of their own |
| A join the club doesn't answer at once leaves the person a `PendingGuest` at the `Reception`: their lines are dropped, going sends a `LeaveClub`, and the event loop sleeps only until the next one is due | nothing new to store or limit, and the local club never makes anyone wait |
| The club answers every command, a message with `MessageSaid`; a line it doesn't answer at once waits in the person's `WaitingLines`, and one unanswered for 10 s drops everyone | answers come in the order asked, so no command ids are needed on a node; the message limit bounds the lines |
| A `Presence` is the machine (0 alone), the run (random, drawn at start) and the connection number; `NodeRestarted` removes the earlier runs of a machine | unique across nodes and restarts, and a restarted node's old users don't stay as ghosts |
| Whom the club hasn't answered waits in the `WaitingRoom`, and every wait (join or line) is a `Waiting`, which holds the 300 ms and the 10 s | one home for the times; the `Reception` keeps the butlers and the club's silence |
| `text` hides UTF-8, characters and the rule for what may be shown behind one class, `Text`, with `Text.Stream` for text in pieces | several modules need it, none of them a screen; callers ask what they mean, not for the pieces |
| `Text.characterEndAt` lets the terminal wrap a line by index; `characters` stays for where it isn't busy | wrapping runs for every delivery, and a list of one `String` per character doubled the garbage collections (measured 2026-12-05) |
| The program's packages depend one way: `house` → `command`, with `visitlog` below both | the file list tells where a typed line goes |
| `screen` is a module of its own: all a person sees and types goes through `Screen`, and only it uses `terminal` | the screen had two ways in, the words and the terminal |
| Each part of the program has one area: `Reception` who is in, `Doorman` who comes in, `Butler` one person's visit | a change has one obvious place |
| A visit ends only by the `Reception`'s check-out, at a shutdown too: `Butler.end` ends what is on the connection, then the reception tells the club of the leave, as it told it of the join | one path for every end, and joining and leaving the club have one owner |
| The words about a visit are `screen`'s on the screen and `VisitLog`'s in the log | each has one home |
| The nick a person wants comes into the chat as `Text` (`Join`, `ChangeNick`), not as a string | the chat sees the bytes as they came, so a name with a byte that isn't UTF-8 needs no sentinel character to be recognised |
| The chat's commands and events name a person by a `Presence` that the program gives, and the key only keeps one person from being in twice | a second login with the same key must not be told what is meant for the first |
| A typed line is parsed into what it asks for with each argument already its value (`Nick`, `NickColor`, a width), each command parsing its own in its `UserCommand` entry; `Butler` only carries it out | everything that turns typed text into values is in one place, and a new command is one entry |
| One person has one `Butler` for the whole visit: it takes what the connection tells, carries out a line as the house rules allow, takes to the `Mailroom` what is for the club, brings the person all the club says onto the `Badge` and to the screen, and sees them out; the `Badge` only shows who the person is and how they look now | a visit is a time and not someone who can act; one servant for one person fits the story and holds what it works with |
| The shared part is the `club` (module, `Club`, `ClubCommand`, `ClubEvent`, `ParsedLine.ForClub`), not the chat: rooms are in a club, and chat stays the product's name | the name of the part with the rooms fits the house the program is, before more rooms and Raft build on it |
| The program is a `Clubhouse`, which alone knows how its parts follow each other (a mediator): the `Doorman` outside looks only at the name and lets a `Guest` past without knowing who is inside, the house takes the guest to the `Reception`, which checks them in with the club, keeps the visits and hands them what the club says; a `Butler` serves each person; only someone let in gets a `Badge` | each part does one thing and knows only what it needs; the local check and the shared one are at different desks, as under Raft; the order is the real one |
| How a nick is written is a house rule (`HouseRules.kt`), asked by the `Doorman` and at `/nick`; whether it is taken is only the club's | a nick has one home under Raft: a second copy of the nicks could let two nodes give out the same one |
| `ssh` tells a client new to the program (`Connected`, not `LoggedIn`: through the SSH login, still outside the house) apart from one it already has (`FromClient`: `Received`, `Overflowed`, `Ended`); the `Clubhouse` parts them, the door gets the one, the `Reception` and `Butler` only the other | everything comes over one SSH server, so the parting is said once, in a type the compiler checks, and the butler needs no branch for a login it can never get |
| At a shutdown the `EventLoop` only says that the house closes and hands over the last events; `Clubhouse.handleAtShutdown` decides what is still done with them: no line is served, a newcomer hears of the shutdown, an end ends as it did | the loop decides only when, the house what, so the kinds of event are known in one place |
| Only the `Doorman` reads the raw `Client`: the `Guest` carries all the reception needs (connection id, presence, fingerprint, username, nick, log), and `Connections.kt` keeps only what several parts do with a connection (`presence`, `turnAway`, `outputTo`) | the doorman turns the wire's client into the house's guest once, and the reception works only with guests |
| A value that can be computed from what is kept is computed, not kept as well (R14), but for data that crosses a module boundary and that only its maker can compute, as a fingerprint's short form | two copies can't drift apart, and a module's format stays its own |
| Handing on is no finding for a part whose job is putting others together (`Main`, `Clubhouse`, `Reception`) or for a way in (a module's API, the `Clubhouse` to the `EventLoop`); each is named in `docs/design-rules.md` | there the handing on is the job itself, and a name in the rules keeps it from becoming a loophole |
| A code review measures against `docs/design-rules.md` (dependencies, Ousterhout's red flags, Kotlin, the project's rules): a finding names the rule it breaks; who may know what is written there only once it is decided | a review finds the same things each time, and taste is no finding |
| The `Mailroom` is the house's one way to the club: it sends the commands and keeps what the club says in a pigeonhole for each presence until it is taken; the `Reception` only checks in and out, holds the butlers and tells one of mail | the club's traffic has one home, which is what changes under Raft, where the answer comes later than the command |
| A nick is a `Nick` wherever the club gives one back (`Profile`, `Renamed`, `NickChanged`, `NickRefused`, `NickTaken`); two nicks that differ only in letter case are the same name (`Nick.isSameNameAs`), which only one person may have, while a person may change the case of their own | every rule of what a nick is lives in `Nick`, and the compiler stops other text taking a nick's place |
| A club event is an `Answer` to the one who asked (`Welcome`, `JoinRefused`, `Renamed`, `NickRefused`, `ColorChanged`) or `News` of the room (`Joined`, `Left`, `Said`, `NickChanged`); a rename is `Renamed` to the person and `NickChanged` to the others, shown alike | the type says whose an event is, so the badge and the butler need no fingerprint to tell, and a `when` over it needs no `else` |
| Club and Local are one pair on both sides: a typed line is `ParsedLine.ForClub` (becomes a `ClubCommand`) or `ParsedLine.Local`, and a person is told a `ClubEvent` or a `LocalNotice`, the screen's own confirmations (width, rlwrap) included | under Raft only the Club side waits for the majority, and the names show which side a thing is on |
| Each module's way in is its API file; the compiler hides the rest (`internal`, `explicitApi()`), and `checkModuleBoundary` stops the program using what the compiler lets through: libssh through `ssh`, `terminal` through `screen` | a dependency of a module reaches its users in Kotlin/Native, so only a check keeps those layers |
| The chat holds only what needs all users to be decided (a key that is in, a nick that is taken); whether a name is a nick is `Nick.ofOrNull`'s, which the doorman and the line handler ask before anything reaches the chat, so a refused name is answered at once, under Raft too | a check that needs no shared state needs no majority |
| The log is one object, `Log`, for writing, quoting and starting the thread; how bytes are written out safely is the `text`'s | each module has one way in |
| `ssh` gives a key's fingerprint with its short form, which the chat carries to the screen | only the one who makes the fingerprint knows its format |
| The club has one way in, `apply`, and one way out, `takeEvents`: a command's answer is an event for the `Presence` that asked, so `apply` returns nothing; the `Mailroom` keeps them by presence and the `Reception` has each person's `Butler` bring their own, and the answer to a line is shown before its prompt (a rename is told before the new prompt) | one path for every reply, also behind Raft, which needs exactly one command in and one event out |
| Replies wrap at the width, as events do | a long reply broke words |
| The terminal writes the prompt itself and has a call for each place text goes; it holds no words, and is given the prompt, the width report and a handler for the lines | the program need not know when a prompt is due, and one place has the words |
| A key's fingerprint is a `Fingerprint` in the chat and the program | it can't be mistaken for a nick |
| Only data crosses the `ssh` and `chat` APIs and they don't call back, but for the clock `SshServer.startOrNull` takes | the program alone connects them |
| Per-IP limits are the firewall's | the kernel counts without our code |
| A lost connection leaves at once; a second login of a key in the chat is refused | one owner per decision |
| The message limit is per key | a new login must not reset it |
| Tests run by event: Gradle, `check.sh`, git hooks | each has one job |
| The server's allocator uses 16 KiB pages | a quarter less memory at the peak, no CPU cost measured: [load-run.md](load-run.md#allocator-page-size) |
