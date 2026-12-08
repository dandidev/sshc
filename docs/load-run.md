# Load run

A release server and bots on this machine: `./scripts/load.sh [--users 60]`, then join with `ssh -T -p 22222 <name>@127.0.0.1`. The options are the generator's, each with its default: `build/bin/native/loadReleaseExecutable/load.kexe --help` lists them, from one list in `LoadOptions.kt`; a new chart of the report is a column in `REPORT_COLUMNS` (`RunReport.kt`) and a chart in `scripts/load-report.html` that names it. The bots join at random moments of `--join-window` and leave for the last time at random moments of `--leave-window` (by default as long), so that neither happens all at once; the crowd scenario fills and empties along its own curve instead. The report is in `build/reports/load/<time>/`; exit 0 means every message arrived and the server gave back its files and threads.

## Three nodes

`SSHC_LOAD_NODES=3 ./scripts/load.sh [options]` starts three nodes of a cluster instead of one server: their SSH ports are `SSHC_LOAD_PORT` and the two after it, the bots go round them, and the log of each node is `node<N>.log` in the run's folder, with its cluster file and its Raft log (`raft<N>`). The generator takes `--nodes port:pid,...` and measures the nodes as one server (CPU, memory, files and threads added up, the busiest thread of all), so that the usual figures can be compared with a run on one node; the report adds a line for each node's CPU and memory.

`iostat -x -d -p <device> 1` watches the disk that holds the run's folder, where the Raft logs are, and is written to `iostat.txt`; the report and `figures.txt` get its writes and flushes per second, the average time of each and how busy the disk was. The last report of `iostat` is taken as the run's last second, so the time axis may be a second or two off. The disk is the run's folder's: on a disk that other programs write to, their writes are in the figures too, which is the case worth seeing; to measure a disk of its own, make `build/reports` a link to it. Without `iostat` the run goes on without the disk.

`scripts/compare-runs.sh <run folder> <run folder>` puts the `figures.txt` of two runs side by side.

## Faults while the bots chat

The nodes are started by the fault program (`faults.kexe`, `FaultMain.kt`), not by the script: it writes the cluster files, starts each node, waits until it listens and prints `ready port:pid,...`, which the script gives the generator as `--nodes`. With `SSHC_LOAD_FAULTS=<plan>` it also does the faults of a named plan (`FAULT_PLANS` in `fault/FaultPlans.kt`: `all-cases`, `leader-kill`) to the nodes while the bots chat, from the moment the generator puts `bots-in` in the run's folder, once the join window is over. A plan is written like the bots' scripts (`faults("name") { val killed = kill(leader); awaitLeader(); wait(30.seconds); restart(killed); awaitCaughtUp(killed) }`); the program finds the leader from the nodes' logs, where each node writes `the leader is node N` when it learns of one, and writes what it did to `faults.jsonl`. `SSHC_LOAD_SNAPSHOT_EVERY` and `SSHC_LOAD_SNAPSHOT_KEEP` set the nodes' snapshots, small enough for a node that comes back to be sent one. A network split is not among the faults: it needs root.

The generator follows `faults.jsonl`: it measures a node started again by its new process, and a bot whose connection is lost logs in again on the next node, up to ten times two seconds apart. At the end each fault is judged by its kind (`fault/FaultVerdict.kt`): a kill, a stop or a freeze as long as the cluster's silence (10 s) loses the node, so its bots must be told within 10 s, once it can act, and come back, and the bots of the other nodes must lose no connection and no message of the senders that stayed; a shorter freeze must lose nothing; a node that ends by itself, other than right after a long freeze, crashed. The report draws a dashed line on every chart for each thing done to a node and lists the verdicts; with faults a run is clean when every bot joined, no message came twice or out of order, and every verdict is as expected.

First run (2026-12-06, 10 bots, 30 s of chat, `--join-window 10s`, one disk with other programs on it), one node against three:

| | one node | three nodes |
|---|---|---|
| latency p50 / p95 | 2.0 / 3.2 ms | 101 / 110 ms |
| CPU, mean (100 is one core) | 0.14 % | 211 % |
| busiest thread of a node, mean | 0.1 % | 98 % (nodes 1 and 2; node 3 idle) |
| wakeups a second | 21 | 1383 |
| memory, peak | 13 MiB | 54 MiB |
| disk: writes a second / time of a write, mean / worst | – | 4.0 / 0.39 ms / 5.2 ms |

Every message arrived in both. The reactor threads of nodes 1 and 2 were near a full core each from the first second, with no bot in the room, while node 3 was idle; three nodes started by hand, without the generator or `iostat`, did the same. A trace showed why: a socket the link dials was watched for being writable and never let go, so the link's epoll was always ready and the reactor never slept; only nodes that dial (a lower number dials a higher one) had such a socket. Fixed: three idle nodes now use about 0.5 % each. The 100 ms a message took was libraft's heartbeat, 100 ms by default: a follower applies a command only when the next heartbeat tells it what is committed. With the heartbeat set to 20 ms for a try, the same run took 23 ms; it is 50 ms now.

100 bots for 20 minutes, the defaults otherwise (a message in the room every 1–5 s, about 20 a minute), the same day, one node against three with the 50 ms heartbeat ([1 node](load-results/2026-12-06-100-users-1-node), [3 nodes](load-results/2026-12-06-100-users-3-nodes)):

| | one node | three nodes |
|---|---|---|
| clean, missing | yes, 0 of 37 528 | yes, 0 of 37 528 |
| latency p50 / p95 / p99 | 12 / 25 / 30 ms | 60 / 71 / 78 ms |
| CPU, mean / highest (all nodes together) | 0.5 / 5.0 % | 4.6 / 10.0 % |
| wakeups a second | 21 | 152 |
| memory, peak (all nodes together) | 21 MiB | 58 MiB |
| disk: writes a second, time of a write mean / worst, busy at most | – | 2.7, 1.0 / 11 ms, 9.5 % |

What three nodes add to a message is about the heartbeat; the disk, which other programs write to as well, is not what holds it up at this rate. The flush columns of `iostat` read 0 on this disk.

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
