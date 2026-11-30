# Load run

A release server and bots on this machine: `./scripts/load.sh [--users 60]`, then join with `ssh -T -p 22222 <name>@127.0.0.1`. The report is in `build/reports/load/<time>/`; exit 0 means every message arrived and the server gave back its files and threads.

## Memory

RSS follows the highest number of connections: retention by the allocator, not a leak (2026-11-22). Measure with `scripts/memory/measure.sh`; runs are in [memory-runs](memory-runs).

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
