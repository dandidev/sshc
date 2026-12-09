# Load run

A release server and bots on this machine: `./scripts/load.sh [--users 60]`, then join with `ssh -T -p 22222 <name>@127.0.0.1`. The options are the generator's, each with its default: `build/bin/native/loadReleaseExecutable/load.kexe --help` lists them, from one list in `LoadOptions.kt`; a new chart of the report is a column in `REPORT_COLUMNS` (`RunReport.kt`) and a chart in `scripts/load-report.html` that names it. The bots join at random moments of `--join-window` and leave for the last time at random moments of `--leave-window` (by default as long), so that neither happens all at once; the crowd scenario fills and empties along its own curve instead. The report is in `build/reports/load/<time>/`; exit 0 means every message arrived and the server gave back its files and threads.

## Three nodes

`SSHC_LOAD_NODES=3 ./scripts/load.sh [options]` starts three nodes of a cluster instead of one server: their SSH ports are `SSHC_LOAD_PORT` and the two after it, the bots go round them, and the log of each node is `node<N>.log` in the run's folder, with its cluster file and its Raft log (`raft<N>`). The generator takes `--nodes port:pid,...` and measures the nodes as one server (CPU, memory, files and threads added up, the busiest thread of all), so that the usual figures can be compared with a run on one node; the report adds a line for each node's CPU and memory.

`iostat -x -d -p <device> 1` watches the disk that holds the run's folder, where the Raft logs are, and is written to `iostat.txt`; the report and `figures.txt` get its writes and flushes per second, the average time of each and how busy the disk was. The last report of `iostat` is taken as the run's last second, so the time axis may be a second or two off. The disk is the run's folder's: on a disk that other programs write to, their writes are in the figures too, which is the case worth seeing; to measure a disk of its own, make `build/reports` a link to it. Without `iostat` the run goes on without the disk.

`scripts/compare-runs.sh <run folder> <run folder>` puts the `figures.txt` of two runs side by side.

A load run only gives load: nothing is done to the nodes while it runs. What the cluster does under faults is checked by the tests ([testing.md](testing.md)). A bot whose connection is lost logs in again on the next node, and the run counts it as lost.

### What an idle cluster costs

Measured on 2026-12-09 on this machine, release build, no client, 120 s each, twice (the two agree within 0.03% in total); CPU of one core, from `/proc/<pid>/task/*/schedstat`:

| Setup | All nodes | Leader | Each follower | Leader's wakeups |
|---|---|---|---|---|
| one server | 0.11% | | | 21/s |
| three nodes, `heartbeat` 50 ms (the default) | 2.55% | 1.23% | 0.66% | 62/s |
| three nodes, 200 ms | 0.87% | 0.39% | 0.24% | 31/s |
| three nodes, 500 ms | 0.55% | 0.21% | 0.17% | 24/s |

So the heartbeat is most of what an idle cluster costs, and nearly all of it is the main thread; the GC thread is under a tenth of a percent. A longer heartbeat makes a message on a follower wait about as long ([parameters.md](parameters.md)), which these runs didn't measure.

## Memory

RSS follows the highest number of connections: retention by the allocator, not a leak (2026-11-22). Measure with `scripts/memory/measure.sh`; runs are in [memory-runs](memory-runs).

The same holds in a cluster (2026-12-08): five waves of 100 bots, 500 joins, then quiet. Memory rises in the first wave and stays: with one server 17–19 MiB in each quiet stretch (10 before the bots), with three nodes together 61–63 MiB (50 before). The three nodes' level crept up 1.2 MiB from the first quiet stretch to the last; that this is the Raft log kept until the first snapshot is a guess, not measured. Reports: [three nodes](load-results/2026-12-08-100-users-waves-3-nodes/report.html), [one server](load-results/2026-12-08-100-users-waves-1-server/report.html).

Since the log module (#72) an idle server uses about 1.1 MiB more (2026-11-26, builds compared, with 128 KiB pages): the startup line goes through `Log` on the main thread (+0.75 MiB) and the log thread starts before the server (+0.37 MiB). A fixed cost, about 0.1 MiB under load (one run each), left as it is. Why one line costs that much is unproven; probably new allocator pages.

### Allocator page size

The server is built with `fixedBlockPageSize=16`. Kotlin/Native (2.3.20) gives objects up to 1 KiB a page for each 8-byte size and thread, resident as a whole when it is made, so the default 128 KiB pages stay mostly empty. The option isn't in Kotlin's documented list: measure again after a Kotlin upgrade.

Measured on 2026-11-29 with 200 OpenSSH clients on this machine, each typing a line every 5–40 s for 45 s (script not kept; latency not measured):

| Pages | Idle RSS | Peak RSS | Heap after a GC, median | All GC time |
|---|---|---|---|---|
| 128 KiB | 14.4 MiB | 37 MiB | 18 MiB | 338 ms |
| 16 KiB | 9.7 MiB | 27 MiB | 9 MiB | 333 ms |

RSS is the middle of three runs, with no difference in CPU; heap and GC time are one run each, with about 9600 live objects in both.

Tried and left out:

| Setting | Why not |
|---|---|
| `fixedBlockPageSize=4` | 2 MiB less again, but a page holds only 3 objects of the largest size (from the runtime's source) |
| `pagedAllocator=false` | peak 24 MiB, about 20% more CPU |
| `GC.targetHeapBytes` and `minHeapBytes` of 1 MiB, with 16 KiB pages | peak 24 MiB, about 20% more CPU |
| `GC.maxHeapBytes` of 8 MiB, `GC.regularGCInterval` of 1 s | no gain; memory comes back within 30 s of clients leaving anyway |
| `latin1Strings` | about 1 MiB, experimental |
| `disableMmap` | the same peak; less only before the heap has grown |
| `gc=cms` or `stwms`, `gcMarkSingleThreaded`, `smallBinary`, `MALLOC_ARENA_MAX=1` | no less memory |

## Saved results

[load-results](load-results); the folder name says what differs. `scheduled`/`polling` and `old`/`new` compare builds that no longer exist.
