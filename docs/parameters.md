# Parameters

`sshc.kexe [port] [hostkey-file] [max-connections]` — defaults 2222, `hostkey`, 256 (logins in progress included).

Limits are named constants in the source. Limits per IP address are the firewall's: [nftables.md](nftables.md).

## Load run

`./scripts/load.sh`: the options and their defaults are in `src/nativeTest/kotlin/load/LoadConfig.kt` and `LoadMain.kt`.
