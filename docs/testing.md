# Testing

- `./gradlew quickCheck` (unit tests and checks, before a commit), `./gradlew fullCheck` (plus functional and screen tests, before a push). The git hooks run them: `./gradlew installGitHooks` once, never `--no-verify`.
- `scripts/check.sh TASK <group>` runs one group; logs are in `build/reports/check/`.
- Screen tests need `tmux`, `rlwrap`, `ssh`, `ssh-keygen`.
- The program's tests put a fake `SshServer` in the real one's place (`FakeSshServer.kt`) and use a real club that notes what it is given (`RecordingClub` in `Fakes.kt`).
- `raft` has behaviour tests of libraft (`raft/src/nativeTest/kotlin/behaviour`) `RaftStorageTest` on real files in a temporary directory (torn and damaged files are made by hand), and tests of three nodes in a simulated network and clock, each with real files (`SimulatedCluster.kt`); libraft is linked with `--allow-shlib-undefined`, as `libuv` is built for a newer glibc than Kotlin/Native's.
- `link` tests run real links on loopback in one process (`NodeLinkTest`), with a hand-made `RawNode` that plays a node by hand for what a link must stand (a wrong key, a changed, replayed or foreign packet, a too long one, a stranger), `SessionTest` and `CipherTest` (what the module assumes of libsodium); they wait on the links' own descriptors, never a fixed time.
- `ClusterConfigTest` is every way a cluster file can be wrong; `ClusterNodeTest` starts two nodes from configurations over real links and files on a clock the test moves, and the cases where a node doesn't start; `EventLoopTest` uses a `FakeCluster` for what the loop asks of the cluster and in which order. `ClusterFunctionalTest` starts three real `sshc` processes (`TestServer` with a cluster file), puts ten users on them and restarts one with a crash.
- `ReplicatedClubTest` runs three nodes in one process (`TestCluster`): a real link on loopback, real files and a club in memory each, on a clock that only the test moves, so that elections take no real time.
- A test that runs a program uses `TestProcess`: a `fork` in Kotlin can hang the run.
