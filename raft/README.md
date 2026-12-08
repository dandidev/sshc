# raft

The decisions of Raft behind one contract, and the only module that sees libraft ([cowsql/raft](https://github.com/cowsql/raft), the system package `raft`). It writes no disk and uses no network: the program does both, on the `reactor`.

## Contract

`RaftApi.kt` is the only public file. A `RaftNode` (made by `RaftNode.create(id, voters, seed, heartbeat, snapshotEvery, snapshotKeep)`) is given a `RaftEvent` by `step` and answers with a `RaftUpdate`:

| In (`RaftEvent`) | |
|---|---|
| `Start(now, saved)` | the node starts, with what it had on disk, or `null` on an empty disk (a new cluster) |
| `Received(now, from, bytes)` | a message from another node; a damaged one is dropped |
| `TimePassed(now)` | the time asked for in `nextTimeoutAt` has come |
| `Submit(now, command)` | a command; only the leader takes it, else `wasSubmitRefused` |
| `Persisted(now, lastIndex)` | the entries up to `lastIndex` are on disk |
| `SnapshotTaken(now, state)` | the caller's state as of the last command it applied, asked for with `isSnapshotDue` |
| `SnapshotPersisted(now)` | the snapshot of `snapshotToInstall` is on disk |

`RaftUpdate` says what to do, in this order: write `termAndVote` and `entries`, only then send `messages`, apply `committed` (only what a majority has on disk), and call again with `TimePassed` at `nextTimeoutAt`. A leader is due at every heartbeat, which `RaftNode.create` takes (`DEFAULT_HEARTBEAT`, 50 ms): a follower learns that an entry is committed, and applies it, only with the next one, so this is about what a command takes on a follower (libraft's default is 100 ms).

A snapshot is the caller's state as bytes, which the module never reads, at an entry of the log. Every `snapshotEvery` entries applied (`DEFAULT_SNAPSHOT_EVERY`, 5000) the update says `isSnapshotDue`, and the caller gives its state with `SnapshotTaken`; the next update has `snapshotToPersist`, which the caller writes before anything else, and the log keeps only the `snapshotKeep` entries before the snapshot (`DEFAULT_SNAPSHOT_KEEP`, 1000). A node too far behind for the leader's log is sent the snapshot instead: its update has `snapshotToInstall`, whose state the caller writes, takes in place of its own, and tells with `SnapshotPersisted`. At the start, `SavedState.snapshot` is the state to begin from, and the commands applied after it follow as `committed`.

A node whose disk is lost is not caught up: the leader still holds it as having all it was given, as Raft takes a disk never to lose what it wrote. Such a node starts from a copy of another node's log directory.

Time is a `Duration` on the caller's monotonic clock; the module never reads a clock. Reactor thread only.

## Inside

- `LibRaftNode` drives libraft through `raft_step` with `raft_init(NULL, NULL)`, so there is no event loop of its own. It keeps a copy of the log since the last snapshot but the kept entries, as libraft names the entries of an append only by their index, and the last snapshot, as libraft names the one to send only by its index. After a timeout it always gives a new time: libraft gives none when a leader only sends a snapshot, and its own time is then past, so the node is called again a heartbeat later, as libraft's own driver ticks.
- `MessageCodec` turns libraft's messages into bytes and back (little-endian, versioned by libraft's own `version` byte); an InstallSnapshot carries the snapshot whole, in one message. A damaged message is turned down by `ByteReader`, which never reads past its bytes.
- Memory follows libraft 0.22.1 (its source and its tests): entries given in are one batch made by `raft_malloc`; the array of entries in an update is only lent and only its batch is freed. The configuration of a snapshot given in (start, taken, persisted) is libraft's from then on; the data and the configuration of an InstallSnapshot that comes in are freed by libraft, or handed to the update, whose data the node frees.

## The disk

`RaftStorage` (a contract in `RaftApi.kt`, `DiskStorage` inside) keeps the log in one directory per node: `state` (term and vote, replaced whole through a rename), `snapshot` (the last snapshot, replaced whole, with a CRC-32) and `log` (a header with the format version and the index of the first entry, then a record for each entry: length, CRC-32, body; a log of version 1 has no index and starts at 1). An entry's body is its term, the code of its kind (0 a command, 1 the configuration, 2 a barrier; the codes never change) and its bytes, the same as in a message between the nodes. `load()` is called once at the start; `write()` before anything of an update is sent, and it returns once the data is on the disk (`fdatasync`). A write over `slowAfter` (1 s) is told to a callback, which only logs. Writing from an earlier index cuts the file there first. `writeSnapshot()` writes the snapshot first, then the kept entries to a new log that takes the old one's place, so that a stop between the two leaves every entry in one or the other.

At the start a last record that was cut short or fails its CRC is cut off, as only a tear can end a log; one that fails in the middle, a damaged state or snapshot file, a log without a state file, a log of another version, a gap in the entries or between the snapshot and the log is a `StorageException`, and the program must not go on after it.

## Tests

Besides the cases written by hand, `RaftSafetyTest` plays random runs of three simulated nodes, each from a seed that plays it again: commands, stopped and restarted nodes, a network that loses and holds up messages and is cut in two. After each it checks Raft's safety (one leader a term, the same commands in the same order on every node, nothing applied lost) and that the cluster, healed, applies a last command everywhere; a broken run names its seed, and `RandomRun(seed).play()` plays it again.

## Not yet

A snapshot sent in pieces, changes of membership (and with them a node whose disk is lost); see [../docs/plan.md](../docs/plan.md).
