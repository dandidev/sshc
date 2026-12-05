# Parameters

`sshc.kexe [port] [hostkey-file] [max-connections]` — defaults 2222, `hostkey`, 256 (logins in progress included).

Limits are named constants in the source. A join the club doesn't answer is told after 300 ms and given up after 10 s; a line is told after 300 ms too, and after 10 s without an answer everyone is dropped (`Reception.kt`). Limits per IP address are the firewall's: [nftables.md](nftables.md).

## Load run

`./scripts/load.sh`: the options and their defaults are in `src/nativeTest/kotlin/load/LoadConfig.kt` and `LoadMain.kt`.
