# Parameters

`sshc.kexe [port] [hostkey-file] [max-connections] [--cluster cluster-file]` — defaults 2222, `hostkey`, 256 (logins in progress included). Without `--cluster` the program runs alone.

## Cluster file

Lines of `name=value`; empty lines and lines starting with `#` are skipped; a wrong, missing, unknown or doubled name stops the start, and the log says which.

| Name | Meaning |
|---|---|
| `node` | this node's number, above 0, the same in every file for the same machine |
| `listen` | the IPv4 address and port the link listens on, as `127.0.0.1:7001` (a name is never looked up) |
| `peer.<number>` | the address of another node, one line for each; at least one |
| `key-file` | a file of exactly 32 bytes, the same on every node, that proves and seals what the nodes send; keep it private |
| `log-dir` | the folder of this node's Raft log, made if it isn't there; on a disk that nothing else writes to |

A relative path is relative to the folder the program is started in. The program needs `libraft` and `libsodium` (and so `libuv`, `lz4`) to run, with or without `--cluster`.

Limits are named constants in the source. A join the club doesn't answer is told after 300 ms and given up after 10 s; a line is told after 300 ms too, and after 10 s without an answer everyone is dropped (`Reception.kt`). In a cluster, a node the leader hasn't heard from for 10 s is taken for gone and its users leave, and a node that has known of no leader for 10 s stops with exit status 4, to be started again by whatever runs it (`ReplicatedClub.kt`, `Main.kt`), and the leader's heartbeat is 50 ms (`raft`, `LibRaftNode.kt`). Limits per IP address are the firewall's: [nftables.md](nftables.md).

## Load run

`./scripts/load.sh`: the options and their defaults are in `src/nativeTest/kotlin/load/LoadConfig.kt` and `LoadMain.kt`.
