# Testing

- `./gradlew quickCheck` (unit tests and checks, before a commit), `./gradlew fullCheck` (plus functional and screen tests, before a push). The git hooks run them: `./gradlew installGitHooks` once, never `--no-verify`.
- `scripts/check.sh TASK <group>` runs one group; logs are in `build/reports/check/`.
- Screen tests need `tmux`, `rlwrap`, `ssh`, `ssh-keygen`.
- The program's tests put a fake `SshServer` in the real one's place (`FakeSshServer.kt`) and use a real club that notes what it is given (`RecordingClub` in `Fakes.kt`).
- `raft` has behaviour tests of libraft (`raft/src/nativeTest/kotlin/behaviour`) and tests of three nodes in a simulated network, clock and disk (`SimulatedCluster.kt`); libraft is linked with `--allow-shlib-undefined`, as `libuv` is built for a newer glibc than Kotlin/Native's.
- A test that runs a program uses `TestProcess`: a `fork` in Kotlin can hang the run.
