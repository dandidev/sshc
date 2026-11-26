# Load run

A realistic chat on this machine: a release server and bots, while you watch from inside. It checks that every message arrives, and measures latency, CPU and memory. It is not a stress test. Options: [parameters.md](parameters.md#load-run); code: `scripts/load.sh`, `src/nativeTest/kotlin/load/`.

## Running

1. `./scripts/load.sh [--users 60]`, from the repository root.
2. Join with `ssh -T -p 22222 <name>@127.0.0.1`; compare the host key fingerprint it prints. After `./gradlew clean` the key is new.
3. Don't run heavy programs meanwhile. Ctrl-C stops early and still writes the report.
4. The summary names the report, `build/reports/load/<time>/report.html`; exit 0 means a clean run.

A scenario is a set of bot scripts (`persona/Scenarios.kt`); `client/` plays them, `model/` knows what should arrive, `LoadRunner` is the clock.

## The result

- **CLEAN:** every bot joined, none was lost, and every message reached everyone present, once and in order. What was on its way to a bot that quit is not a fault.
- **NOT RELEASED:** the server kept files or threads after the bots left.
- Missing deliveries are listed by receiver, sender, text and minute.
- The status line shows bots, messages, latency (p50, p95), the server's CPU, busiest thread, memory, files, threads and wakeups, and the generator's CPU.
- Steadily growing memory points to a leak; latency with high CPU to a busy server, without it to a busy machine.

## Memory

RSS follows the highest number of connections there ever was (about 0.04 MiB each): it is retention by the allocator, not a leak (measured 2026-11-22; `malloc_trim(0)` gave back 3.8 MiB, the floor stayed about 19 MiB over 3 hours). About 5 MiB outside glibc was not examined. Measure with [`scripts/memory/measure.sh`](../scripts/memory/measure.sh); runs are in [memory-runs](memory-runs).

## Saved results

To add one, copy `report.html` and `data.js` into `load-results/<date>-<what differs>` and add a row.

| Run | Latency p50 / p95 / p99 | Server CPU average / highest | Result |
|---|---|---|---|
| [2026-11-05, 20 users](load-results/2026-11-05-20-users/report.html) | 1.4 / 2.7 / 3.2 ms | 0.2% / 2% | Clean |
| [2026-11-05, 60 users](load-results/2026-11-05-60-users/report.html) | 2.9 / 6.9 / 8.2 ms | 0.3% / 34.8% | Clean |
| [2026-11-18, 200 users, every 30 s, scheduled](load-results/2026-11-18-200-users-30s-scheduled/report.html) | 9.7 / 21.2 / 25.3 ms | 3.7% / 9.0% | Clean |
| [2026-11-18, 200 users, every 30 s, polling](load-results/2026-11-18-200-users-30s-polling/report.html) | 10.6 / 23.2 / 27.6 ms | 3.8% / 8.0% | Clean |
| [2026-11-18, 200 users, every 5 s, scheduled](load-results/2026-11-18-200-users-5s-scheduled/report.html) | 7.5 / 19.5 / 25.3 ms | 12.1% / 15.1% | Clean |
| [2026-11-21, 300 users, a crowd of up to 150, 3 hours](load-results/2026-11-21-300-users-crowd-3h/report.html) | 7.5 / 23.2 / 35.7 ms | 1.3% / 10.1% | Clean |
| [2026-11-18, 200 users, every 5 s, polling](load-results/2026-11-18-200-users-5s-polling/report.html) | 7.5 / 19.5 / 25.3 ms | 12.0% / 15.1% | Clean |
| [2026-11-21, 100 users, 28 waves of 2 hours](load-results/2026-11-21-100-users-waves-2h/report.html) | 9.7 / 25.3 / 32.8 ms | 0.6% / 12.0% | Clean |
| [2026-11-25, 100 users, old server (main), run 1](load-results/2026-11-25-100-users-refactor-old-1/report.html) | 9.7 / 30.0 / 35.7 ms | 9.9% / 16.1% | Clean |
| [2026-11-25, 100 users, new server (refactor), run 1](load-results/2026-11-25-100-users-refactor-new-1/report.html) | 9.7 / 27.6 / 35.7 ms | 10.1% / 18.0% | Clean |
| [2026-11-25, 100 users, old server (main), run 2](load-results/2026-11-25-100-users-refactor-old-2/report.html) | 9.7 / 27.6 / 35.7 ms | 10.5% / 17.1% | Clean |
| [2026-11-25, 100 users, new server (refactor), run 2](load-results/2026-11-25-100-users-refactor-new-2/report.html) | 9.7 / 27.6 / 35.7 ms | 10.5% / 20.2% | Clean |
