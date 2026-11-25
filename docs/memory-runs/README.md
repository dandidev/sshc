# The memory runs

The runs behind the memory part of [`docs/load-run.md`](../load-run.md#memory), made with [`scripts/memory/measure.sh`](../../scripts/memory/measure.sh) on 2026-11-21 and 22, glibc 2.44, Kotlin 2.3.20, one machine with 8 cores. In each folder:

- `load.log`: what the load generator printed, a line each second and the summary.
- `samples.log`: the server's memory every 20 s from `/proc/<pid>/status`: time, what it was taken for (`periodic`, or `valleyN_before_trim` / `valleyN_after_trim` / `trimN_before_trim` / `trimN_after_trim`), bots present, `rss_kib`, `anon_kib`, `file_kib`, `threads`.
- `server.log`: the server's log; the `MSTAT` lines are glibc's figures (`arena_kib` the size of the arenas, `in_use_kib`, `free_kib`, `mmapped_kib`, `releasable_top_kib`) at each sample, with `before_trim` and `after_trim` for a trim; the `Connect` and `Lost` lines are the server's own.
- `smaps-*.txt`: the anonymous mappings of the server that held the most (resident KiB, size, permissions, range), and the totals, at the peak, and before and after each trim.
- `figures.txt`: the figures of the run.

The report data (`data.js`) is left out for size; the report of the 3-hour crowd is in [`docs/load-results/2026-11-21-300-users-crowd-3h`](../load-results/2026-11-21-300-users-crowd-3h).

| Folder | What it was | Command (after `scripts/memory/measure.sh <folder> "<environment>"`) |
|---|---|---|
| `r1-default-100` | 100 bots, 3 waves | `--scenario waves --users 100 --private-share 0 --notes 0 --join-window 20s --stay 90s --away 150s --duration 600s --settle-before 60s --settle-after 150s --min-gap 1s --max-gap 3s` |
| `r2-arena1-100` | the same with `MALLOC_ARENA_MAX=1` | the same, environment `MALLOC_ARENA_MAX=1` |
| `r3-default-150` | 150 bots, 3 waves, a higher peak | the same with `--users 150`, and `PEAK_BOTS=130` |
| `crowd-3h` | the crowd of 3 hours, trimmed every hour and at the end | `--scenario crowd --users 300 --duration 3h --max-present 150 --stay 20m --away 30s --abrupt 0.2 --min-gap 200ms --max-gap 300ms --join-window 1m --settle-before 60s --settle-after 120s`, with `TRIM_EVERY=3600 PEAK_BOTS=120` |

The tool adds one thread to the server, so it has 7 threads, not 6.
