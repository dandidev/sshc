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

`RaftUpdate` says what to do, in this order: write `termAndVote` and `entries`, only then send `messages`, apply `committed` (only what a majority has on disk), and call again with `TimePassed` at `nextTimeoutAt`.

Time is a `Duration` on the caller's monotonic clock; the module never reads a clock. Reactor thread only.

## Inside

- `LibRaftNode` drives libraft through `raft_step` with `raft_init(NULL, NULL)`, so there is no event loop of its own. It keeps a copy of the log, as libraft names the entries of an append only by their index.
- `MessageCodec` turns libraft's messages into bytes and back (little-endian, versioned by libraft's own `version` byte); it carries no snapshots yet. A damaged message is turned down by `ByteReader`, which never reads past its bytes.
- Memory follows what libraft's own tests show: entries given in are one batch made by `raft_malloc`; the array of entries in an update is only lent and only its batch is freed.

## Not yet

The disk (append-only, segmented), the link between nodes, snapshots, changes of membership; see [../docs/plan.md](../docs/plan.md).
