# Plan

Rooms, private conversations and three nodes. **Not built.** What runs today: [how-it-works.md](how-it-works.md).

## Rooms and private conversations

- A user is one per key, with the same nick and color in every room. Leaving the club leaves every room and closes their private ones.
- A room knows who is in it and sends to everyone but the sender. Everyone starts in `#main`; replies to commands don't go through a room.
- `@bob hi` or `/msg bob hi` opens the private room of the two keys, sends there and takes the sender into it, out of `#main`.
- Bob gets a notice for every private message, without its text; only inside the room does he see it.
- A private line starts like the viewer's prompt: `@bob alice: szia`.
- `/go @bob`, `/go #main` move you; the room's last messages are shown.
- `/leave @bob` leaves it (Bob is told; writing again reopens it); `/delete @bob` removes it for both; `/rooms` lists them.
- Errors: "carol is not here", "no conversation with bob", "too many conversations" (over 10).
- Rooms keep 20 messages; the message limit covers `/msg` and `@`.
- Later: saved conversations.

## Three nodes

The club is deterministic and changed only by the `ClubCommand`s given to `Club.apply`, which applies them at once today. With Raft another `Club` stands before it and applies them after a majority.

- **Replicated:** users, rooms, who is logged in where.
- **Local:** connection, terminal, visit, message limit.
- A `Presence` is three numbers: the machine (the node's number in the cluster, 0 when the program runs alone), the run (random, drawn at each start) and the connection's number. A node that starts gives the log `NodeRestarted(machine, run)` first thing, once there is a leader: everyone of that machine on an earlier run leaves, on every node, with `Left` shown to the room, and their nick and key are free. That covers a quick restart and a whole cluster that starts again; a machine that stays down the leader sees (below).
- Randomness and time come in the command.
- A command's reply arrives as an event after the majority; only local commands answer at the cursor.
- Built, for a club that doesn't answer at once. The prompt comes at once, and success isn't signalled. Only a command waiting over 300 ms for the majority gets `* waiting: <line>` above the typed line, and then `* sent: <line>`.
- The club answers every command, a message too, so that the node knows it went through.
- A command unanswered after 10 s gets `* not confirmed: <line>`, as the node can't know whether it went through or will; the node then gives up and drops all its users, those who only read too.
- Built for a join, which waits for the answer of a club that doesn't give it at once. A join waits for the majority: until the welcome the person only waits. Over 300 ms they get `* waiting to join`; after about 10 s `* could not join, try again later`, and the connection is closed, so that waiting logins don't pile up.
- Someone who goes while their join waits is sent a `LeaveClub`, so that they don't stay in the club afterwards.
- Built: a lost node. The leader appends, after 10 s of hearing nothing from a machine (twice the longest a write stalled on a shared disk), one entry, `NodeLost`, that all users of that machine leave; a new leader counts from its election. A cut-off node that hears the cluster again applies it too, and drops its users with "lost contact with the club". A node that knows of no leader for 10 s drops its users the same way and stops with exit status 4; the install notes must say to run it with a restart policy (Docker `restart: always`), and its restart then removes its users everywhere.

## The Raft library

[cowsql/raft](https://github.com/cowsql/raft) (Arch `raft`, LGPL-3.0 with a linking exception, needs `libuv` and `lz4`): a tried library in C. A dependency of the `raft` module, which is not yet used by the program.

- Driven through `raft_step`, with `raft_init` given neither I/O nor state machine: events go in (a message, a timeout, a command, entries persisted) and what to persist and send comes out, so it can run on the `reactor` without an event loop of its own.
- Ours to write: the network between the nodes, the log and the vote on disk, snapshots. An append to send names only where its entries are in our log.
- Who frees which memory is not told by the header; the upstream `test/lib/cluster.c` shows it. It needs a thin adapter with tests of its own.
- Tried with 0.22.1 and Kotlin/Native in a throwaway program, three instances in one process with a simulated network and clock: a leader was elected, a command reached all three, another leader took over from a stopped one, and one node alone committed nothing.
- The release is of 2024-03 and the last commit of 2025-12.
- A second throwaway program kept the term, the vote and the log in files and restarted nodes: one node came back from its files and caught up, and a whole cluster that was stopped and started again elected a leader, kept its commands in order and took a new one. Without the log saved, the restarted node couldn't catch up. It rewrote whole files; a real log is appended to and in segments. Still not tried: a write cut short, a damaged file, the network, snapshots, changes of membership.
- Not chosen: RedisLabs/raft (last commit 2023-06), kraft (no native target), one of our own.

## The way of a command

A new module `raft` (the only one that sees libraft) only decides: what goes in is "time has passed", "a message came from another node", "a new command came" and "these entries are on disk", and what comes out is "write this", "send this to that node", "this is on a majority, apply it" and "call again at this time". The program does the disk, the network and the clock, on the `reactor`.

- A `Club` that stands before today's one takes the command from the `Butler` with `apply`, turns it to bytes and gives it to the `raft` module. Only what is on a majority's disks is applied to the club inside, and only then do its events show in `takeEvents`: what the club gives back is already saved on several machines. The club itself is only in memory and is built again from the log at a start.
- Only the leader takes a command. On a follower the command goes to the leader over the link between the nodes; the leader appends it, and after the majority every node applies it, the follower too, which gives the person the result from its own club by the node in their `Presence`. Nothing is sent back. The person sees the same as on the leader: `* waiting`, then `* sent`. If the leader changes on the way, the command may be lost, and the 10 s rule above is what they see; with no leader the line waits on the follower.
- The link between nodes carries two kinds of messages: Raft's own, and commands passed to the leader.
- What keeps a bad command from harming is the types (`Nick`, `NickColor`) and an `apply` that never throws: a command about someone not in the club changes nothing. The one new place is the function that turns bytes to a command, which turns a damaged entry down. Whether a command is right (a nick that is free) is decided only by its place in the log, on every node alike; a quick answer from the node's own state is a later matter (see the prompt after `/nick` below).
- Every node holds all the users, up to what it has applied: it may be a little behind.

## The log on disk

- What a command is in the log: the bytes of `encodeCommand` (`club`), which start with their own version, so that the format can change; the log file has its version too.

- Written on the `reactor`, in the round's own rhythm: one `fdatasync` for everything a round has to save, before any message of that round goes out. No thread of its own until a measurement asks for one. The club only gets what is committed, so a slow write delays messages and never lets the club run ahead.
- If a write takes over 1 s, the server writes a line about it in its log and goes on. It does not give up or stop.
- Measured with a small program, not with the server, which writes no such log yet: 35 writes of 120 bytes a second, the rate of a round with 100 users, each with `fdatasync`, on one SSD.
  - On an idle disk: 2 ms usually, 49 ms at worst in a minute.
  - With another program writing hard to the same disk: 20 ms usually, 4.3 s at worst, and only 392 of the 2100 writes fit in the minute. The disk does one `fsync` after another, so whatever else writes to it is in the way.
- So on each node the Raft log gets a disk that nothing else writes to; the install notes must say so. A folder or a partition of a shared disk is not enough.
- To measure later: the real server writing its log, under the 100-user load.

## Built so far

`ReplicatedClub` (package `cluster`, `src/clusterMain`) is the `Club` of a node in a cluster: `apply` writes the command as bytes (`encodeCommand`); the leader puts it in the log, a follower passes it to the leader over the link (one byte says whether a message on the link is Raft's or a command), and with no leader it waits in a list of at most 1024. Only what is committed is applied to the club inside, a command that can't be read is skipped and told, on every node alike. `advance` is the round: it reads the link, lets Raft decide, writes before it sends, and applies; `timeUntilDue` and `wakeFd` say when to call it. `Main` starts it as a `ClusterNode` when given `--cluster <file>` (see `docs/parameters.md`), and runs alone otherwise. The program links `libraft` and `libsodium` (and so needs `libuv` and `lz4`) at run time even when it runs alone: the install notes must say so.

## Open

- The link between nodes is built as the `link` module, proved and sealed with one cluster key (no forward secrecy, no key for each node yet), and the program reads the key and the addresses from the cluster file; the wire format of the two kinds of messages (Raft's, and a command passed to the leader) is the program's.
- A node that is shut down leaves its users in the others' clubs until it starts again (its restart removes them) or the leader's 10 s rule does; a node that stops could ask the cluster once, without waiting, to remove them.
- Raft itself: the log on disk and snapshots are built; a snapshot is sent whole, in one message. A node whose disk is lost isn't caught up (the leader holds it as having everything): the install notes must say to start it from a copy of another node's log directory, until membership changes exist.
- Only `ParsedLine.ForClub` goes through Raft; `ParsedLine.Local` is answered at once on the node.
- The prompt after `/nick`: the new nick at once if the node's own state says it is free and allowed, else the old one. Two users asking for one nick at the same moment: the second is told it is taken, and its prompt is right again after the next Enter.
- Command ids, so a resent command applies once.
- Events of users on other nodes: `Reception.deliver` drops all mail for no one, and so does it for them, each round, so nothing piles up. Under Raft it tells them apart by `Presence.node` and passes them on, to the log for one, instead of dropping them; the club may stop making them for another node's users. Both come with the Raft layer, when that way exists to be tested.
- With more rooms, what differs is decided in `Club`.
- An archive of `#main`, to search back from: whoever joins sees the last 20 messages, which every node holds alike
  (they are part of the club, so a snapshot carries them), and older ones come from the archive. To decide with it:
  an archive each node writes on its own disk has a gap on a node that was sent a snapshot, as the commands it missed
  are gone; the gap is either accepted or filled from another node.
