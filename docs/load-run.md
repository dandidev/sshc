# Load run

A release server and bots on this machine: `./scripts/load.sh [--users 60]`, then join with `ssh -T -p 22222 <name>@127.0.0.1`. The report is in `build/reports/load/<time>/`; exit 0 means every message arrived and the server gave back its files and threads.

## Memory

RSS follows the highest number of connections: retention by the allocator, not a leak (2026-11-22). Measure with `scripts/memory/measure.sh`; runs are in [memory-runs](memory-runs).

Since the log module (#72) an idle server uses about 1.1 MiB more (2026-11-26, builds compared): the startup line goes through `Log` on the main thread (+0.75 MiB) and the log thread starts before the server (+0.37 MiB). A fixed cost, about 0.1 MiB under load (one run each), left as it is. Why one line costs that much is unproven; probably new allocator pages.

## Saved results

[load-results](load-results); the folder name says what differs. `scheduled`/`polling` and `old`/`new` compare builds that no longer exist.
