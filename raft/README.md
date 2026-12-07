# raft

The decisions of Raft behind one contract, and the only module that sees libraft ([cowsql/raft](https://github.com/cowsql/raft), the system package `raft`). It writes no disk and uses no network: the program does both, on the `reactor`.

## Contract

`RaftApi.kt` is the only public file. A `RaftNode` (made by `RaftNode.create(id, voters, seed)`) is given a `RaftEvent` by `step` and answers with a `RaftUpdate`:

| In (`RaftEvent`) | |
|---|---|
| `Start(now, saved)` | the node starts, with what it had on disk, or `null` on an empty disk (a new cluster) |
| `Received(now, from, bytes)` | a message from another node; a damaged one is dropped |
| `TimePassed(now)` | the time asked for in `nextTimeoutAt` has come |
| `Submit(now, command)` | a command; only the leader takes it, else `wasSubmitRefused` |
| `Persisted(now, lastIndex)` | the entries up to `lastIndex` are on disk |

`RaftUpdate` says what to do, in this order: write `termAndVote` and `entries`, only then send `messages`, apply `committed` (only what a majority has on disk), and call again with `TimePassed` at `nextTimeoutAt`. A leader is due at every heartbeat, which `RaftNode.create` takes (`DEFAULT_HEARTBEAT`, 50 ms): a follower learns that an entry is committed, and applies it, only with the next one, so this is about what a command takes on a follower (libraft's default is 100 ms).

Time is a `Duration` on the caller's monotonic clock; the module never reads a clock. Reactor thread only.

## Inside

- `LibRaftNode` drives libraft through `raft_step` with `raft_init(NULL, NULL)`, so there is no event loop of its own. It keeps a copy of the log, as libraft names the entries of an append only by their index.
- `MessageCodec` turns libraft's messages into bytes and back (little-endian, versioned by libraft's own `version` byte); it carries no snapshots yet. A damaged message is turned down by `ByteReader`, which never reads past its bytes.
- Memory follows what libraft's own tests show: entries given in are one batch made by `raft_malloc`; the array of entries in an update is only lent and only its batch is freed.

## The disk

`RaftStorage` (a contract in `RaftApi.kt`, `DiskStorage` inside) keeps the log in one directory per node: `state` (term and vote, replaced whole through a rename) and `log` (a header with the format version, then a record for each entry: length, CRC-32, body). An entry's body is its term, the code of its kind (0 a command, 1 the configuration, 2 a barrier; the codes never change) and its bytes, the same as in a message between the nodes. `load()` is called once at the start; `write()` before anything of an update is sent, and it returns once the data is on the disk (`fdatasync`). A write over `slowAfter` (1 s) is told to a callback, which only logs. Writing from an earlier index cuts the file there first.

At the start a last record that was cut short or fails its CRC is cut off, as only a tear can end a log; one that fails in the middle, a damaged state file, a log without a state file, a log of another version, or a gap in the entries is a `StorageException`, and the program must not go on after it.

## Not yet

Segments (old entries are never removed), the link between nodes, snapshots, changes of membership; see [../docs/plan.md](../docs/plan.md).
