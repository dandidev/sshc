# Testing

- `./gradlew quickCheck` (unit tests and checks, before a commit), `./gradlew fullCheck` (plus functional and screen tests, before a push). The git hooks run them: `./gradlew installGitHooks` once, never `--no-verify`.
- `scripts/check.sh TASK <group>` runs one group; logs are in `build/reports/check/`.
- Screen tests need `tmux`, `rlwrap`, `ssh`, `ssh-keygen`.
- The program's tests fake `SshApi` and renew `ChatApi` (`Fakes.kt`), as friends of both modules (`build.gradle.kts`).
- A test that runs a program uses `TestProcess`: a `fork` in Kotlin can hang the run.
