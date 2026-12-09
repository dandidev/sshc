# Parameters

`sshclub-standalone.kexe [port] [hostkey-file] [max-connections]` — defaults 2222, `hostkey`, 256 (logins in progress included): the club is in memory. `sshclub-node.kexe [port] [hostkey-file] [max-connections] --cluster-config cluster-config-file --node-config node-config-file`: one node of a cluster; both files are required, and the standalone program turns them down.

## Config files of a node

A node has two files, both lines of `name=value`; empty lines and lines starting with `#` are skipped; a wrong, missing, unknown or doubled name stops the start, and the log says which. The cluster config is the same file on every node; the node config is each node's own.

### Cluster config

| Name | Meaning |
|---|---|
| `node.<number>` | a member of the cluster: its number, above 0, and the IPv4 address and port its link listens on, as `node.1=127.0.0.1:7001` (a name is never looked up); at least two lines, one for each node, this one too |
| `heartbeat` | if given, how often the leader tells the others it is there, from `10ms` to `500ms`; 50 ms if not. A message on a follower waits for about this long |
| `silence` | if given, how long the leader hears nothing from a node before its users leave, and a node knows of no leader before it stops, from `2s` to `10m`; 10 s if not |

### Node config

| Name | Meaning |
|---|---|
| `node` | this node's number, above 0, which is one of the `node.<number>` of the cluster config |
| `key-file` | a file of exactly 32 bytes, the same on every node, that proves and seals what the nodes send; keep it private |
| `log-dir` | the folder of this node's Raft log, made if it isn't there; on a disk that nothing else writes to |
| `snapshot-every` | if given, after how many entries a node takes a snapshot of the club, from 10 to 1000000; 5000 if not |
| `snapshot-keep` | if given, how many entries before a snapshot the log keeps, so that a node that far behind is sent entries and not the snapshot, from 1 to 1000000; 1000 if not. The log holds at most `snapshot-every` + `snapshot-keep` entries |

A relative path is relative to the folder the program is started in. Only `sshclub-node` needs `libraft` and `libsodium` (and so `libuv`, `lz4`) to run; `sshclub-standalone` needs neither.

Limits are named constants in the source. A join the club doesn't answer is told after 300 ms and given up after 10 s; a line is told after 300 ms too, and after 10 s without an answer everyone is dropped (`Reception.kt`). In a cluster, a node the leader hasn't heard from for the `silence` of the cluster file is taken for gone and its users leave, and a node that has known of no leader for as long stops with exit status 4, to be started again by whatever runs it; the leader's `heartbeat` is set there too (see above).

## Load run

`./scripts/load.sh`: the options are in `src/nativeTest/kotlin/load/LoadOptions.kt`, their defaults in `load/config/LoadConfig.kt`; `build/bin/native/loadReleaseExecutable/load.kexe --help` lists both.
