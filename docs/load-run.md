# Load run

A realistic chat on this machine: one release server and a room of bots that talk for 20 minutes, while you watch from inside the room. It shows whether every message reaches everyone, how long it takes, and what the server uses in CPU and memory. On its own it is not a stress test: the traffic stays at about 20 messages a minute however many bots there are.

The parameters and their limits are in [parameters.md](parameters.md#load-run), the code in `scripts/load.sh` and `src/nativeTest/kotlin/load/`.

**How the run is built.** What each bot does is a script, written in a Kotlin DSL (`client("alice") { waitUntil(...); connect(); say("..."); quit() }`), and a run plays a scenario, a set of such scripts. `persona/` makes the scripts of a run from the options (talkers, occasional users, readers). `client/` steps one script as time passes over the bot's keyboard (what it types) and link (the connection), `model/` works out who is in the chat and what should arrive, and `LoadRunner` is only the clock and the loop. A scenario is chosen by name with `--scenario` (`SCENARIOS` in `persona/Scenarios.kt`: `chat`, the default, `waves` and `crowd`); a new one is a function that returns a `Scenario` and a new entry in that table. A hand-written scenario also goes in as the `scenario` argument of `LoadRunner`.

## Running it

1. **Start it** in terminal 1, from the repository root:
   ```
   ./scripts/load.sh                 # 20 bots, 20 minutes
   ./scripts/load.sh --users 60      # more bots, same traffic
   ```
   The first build takes about a minute. Then the script prints the command to join, the server's host key fingerprint, and a status line each second.
2. **Join** from terminal 2, with any name:
   ```
   ssh -T -p 22222 <name>@127.0.0.1
   ```
   - The server accepts only public key logins: create a key with `ssh-keygen -t ed25519` if you don't have one.
   - On the first connection compare the fingerprint with the one in terminal 1 before answering `yes`. Never turn off host key checking.
   - You can write too; your messages aren't counted or checked.
   - The host key is kept in `build/load/hostkey`. After `./gradlew clean` a new one is made, and `ssh` warns that it changed: remove the old one with `ssh-keygen -R '[127.0.0.1]:22222'`.
3. **Wait.** Don't run heavy programs, such as a build, at the same time: they would show in the figures.
4. **Stop early** with Ctrl-C in terminal 1, if needed. The bots leave, the server stops and the report is still written, marked as stopped early.
5. **Read the result.** The last lines in terminal 1 give the summary and the report's address: `build/reports/load/<time>/report.html`. The exit code is 0 only for a clean run.

What happens during the run:
- The server first runs 2 minutes with no bots (`--settle-before`): what it holds then is the base for the end.
- Bots join at random moments in the first 2 minutes after that, from 127.0.0.2 on, and stay until the end of the duration.
- Once two bots are in, a message goes out every 1–5 s at random: the next line of Toldi, first canto, from a randomly chosen bot. 15% of the bots write 60% of the messages, 25% only read, the rest write now and then.
- No bot writes oftener than the server takes: a bot waits at least 1.25 s between its messages (`MIN_WRITE_INTERVAL`, a quarter more than the server's limit of one a second), and who may write is drawn from those who have waited. At first few bots are present, so the room is quieter during the joins than the pauses say, and that is as it should be. If the server still refuses a message for its limit, the summary says `refused by the server for its message limit: N` and the run is not clean.
- With `--stay` the bots leave and come back, each for about the stay and then away for about `--away`; with `--abrupt` some of the leaves are a crash (the connection just ends) or a reset, and the server lets the user leave at once, as for a quit. The report shows `visits` and, at the end, the same check of what the server gave back, with the quits, crashes and resets of the whole run behind it. A server that kept a file or a thread of a visit shows as `NOT RELEASED`.
- At the end the bots stop talking, wait 5 s for messages still on their way, and quit. The server keeps running 2 minutes more (`--settle-after`), with a row each second, and the summary compares its open files and threads with those before the bots came: `after the quits: files 6 -> 6, threads 6 -> 6, memory 17.9 -> 22.9 MiB`. More files or threads than before make the run **NOT RELEASED**, and so not clean; memory is only shown, as the allocator may keep it. Then the server stops: you see `* server shutting down`. A run stopped early skips this wait and the check.

## Reading the result

**Status line**, once a second in terminal 1:

| Column | Meaning |
|---|---|
| `time` | Since the start |
| `bots` | Bots in the room |
| `msgs` | Messages sent so far |
| `msg/min` | Messages in the last minute |
| `p50 ms`, `p95 ms` | Delivery latency in the last minute: from sending to arriving at a bot |
| `CPU %` | The server process; 100% is one core. The resolution is 1%, so at low load the values jump between 0 and 2 |
| `thread %` | The server's busiest thread, in practice the reactor |
| `RSS MiB` | The server's resident memory |
| `files` | The server's open files and sockets: about one per bot, plus a few |
| `threads` | The server's threads |
| `wake/s` | How often a server thread went to sleep by itself and was woken, per second, summed over its threads (voluntary context switches): how often the loop wakes |
| `generator CPU %` | The bots' own process, to see that it doesn't limit the run |

**Result: CLEAN** means every bot joined, no connection was lost, and every message reached every bot that was in the room when it was sent: none missing, none twice and none out of order. Order means what the server can promise: two bots never see two room messages in opposite orders (two bots writing at once may be taken in either order, so the order the generator sent them in is no measure), and each bot's own messages arrive in the order it sent them. What was still on its way to a bot that quit is shown apart (`not arrived because the bot left`) and is no fault; if it arrives after all it counts as delivered. Otherwise it says **PROBLEMS FOUND**, and the summary shows which count is wrong. What is said in private rooms is not checked: the summary only counts the private lines sent (`private lines sent, not checked`), so that a run shows the pairs did talk. A line a bot got without being expected to, for example one sent just as it joined, is ignored.

**When deliveries are missing**, the summary says who missed what, to look for what they have in common: how many messages were lost to every receiver and how many to some only; by receiver (with its role, the time the missed messages were sent, `one block` if it missed every message in that stretch and `scattered` if not, and the time it was first seen present); by sender; by text; by minute of the run; and, if lines came twice, the first five of them (`duplicates, first 5`). The report data has them as arrays: `missingByReceiver`, `missingBySender`, `missingByText`, `missingByMinute`.

**report.html** shows the same figures for the whole run, in charts: bots in the room, messages per minute, latency, server CPU, wakeups and preemptions (the times the kernel took the CPU from a server thread), files and threads, server memory and generator CPU. Point at a chart to see the values at that second. Its data is in `data.js` next to it, the server's output in `server.log`, and `figures.txt` has the means and highest values of the figures after the joins, one per line, which the matrix script reads.

What to look for:
- Memory should stay flat once all the bots are in. Growing steadily for the whole run would point to a leak.
- Latency should stay in milliseconds. A rise together with CPU means the server is busy; a rise without it, that the machine is.
- A single CPU spike can come from another program on the machine. It only means something if it comes back.

## The two timings that were compared

Until November 2026 the event loop could be timed in two ways: sleeping until a client signals or the next time in a schedule (scheduled), or also having every visit checked every 500 ms (polling). The two were run at several numbers of bots, on a build of each, and showed no difference up to 200 bots, so polling and the way to choose between them were removed; only the scheduled timing is left. The runs below are the record of that measurement, made with a script and bots in private pairs that no longer exist.

**Result of 2026-11-18**, on this machine (4 cores with hyperthreading, 15 GiB), loopback, medians of 3 runs of 5 minutes, all clean:

| Bots | A message from each bot every | Timing | p95 latency | Server CPU | Reactor thread | Wakeups per second |
|---|---|---|---|---|---|---|
| 10 | 30 s | scheduled / polling | 2.4 / 2.4 ms | 0.1 / 0.2% | 0.1 / 0.1% | 20.7 / 22.7 |
| 50 | 30 s | scheduled / polling | 6.9 / 6.9 ms | 0.4 / 0.5% | 0.4 / 0.4% | 22.2 / 24.0 |
| 100 | 30 s | scheduled / polling | 11.6 / 11.6 ms | 1.1 / 1.2% | 1.0 / 1.1% | 24.0 / 25.7 |
| 200 | 30 s | scheduled / polling | 21.2 / 23.2 ms | 3.7 / 3.8% | 3.5 / 3.6% | 28.1 / 29.5 |
| 200 | 10 s | scheduled / polling | 21.2 / 21.2 ms | 7.9 / 7.8% | 7.5 / 7.3% | 42.0 / 43.3 |
| 200 | 5 s | scheduled / polling | 19.5 / 19.5 ms | 12.2 / 12.0% | 11.5 / 11.3% | 58.8 / 60.3 |

- **No difference between the timings in this range.** The latency is the same, the CPU is within the noise, and the polling timing wakes one to two times more a second. The CPU grows in line with the traffic, and at 200 bots and a message every 5 s the reactor is at 11.5% of one core.
- **What none of it shows:** a real network (loopback has no delay, loss or slow readers), and more than 200 bots.

## Memory

After a wave of users the server's RSS comes down only part of the way (13 MiB empty before, about 22 MiB after), and in the 3-hour crowd it seemed to rise 1.7 MiB an hour. Measured on 2026-11-21 and 22 (glibc 2.44, Kotlin 2.3.20, one machine): **it is no leak but retention.**

- **RSS follows the allocator's high-water mark.** Freed memory stays resident until the process gives it back; glibc's `malloc` (libssh and OpenSSL) keeps freed chunks in its arenas, so the RSS follows the highest number of connections there ever was, about 0.04 MiB for each bot at the peak. The "rise" in the crowd was its rising peaks.
- **What was measured:** glibc's in-use bytes return to 0.84 to 1.0 MiB in every quiet moment; one `malloc_trim(0)` gave back 3.8 MiB, and the floor after a trim stayed at about 19 MiB through 3 hours (at most 0.3 MiB more). `MALLOC_ARENA_MAX=1` changes nothing.
- **Compare runs by** the files and threads, glibc's in-use bytes in a quiet moment and the floor after a trim; by RSS only when their peaks are equal.
- **No action is needed now.** If memory ever mattered: `malloc_trim(0)` when the room is quiet, or an allocator that returns memory eagerly by `LD_PRELOAD` (jemalloc, mimalloc; not tried).
- **Not known:** about 5 MiB of anonymous memory outside glibc (the Kotlin/Native heap and the stacks) was not taken apart into what is alive and what is retained; it grows neither with the peak nor with time.
- **How:** [`scripts/memory/measure.sh`](../scripts/memory/measure.sh) runs a load run with [`mstat.c`](../scripts/memory/mstat.c) preloaded into the server, which prints glibc's figures on `SIGUSR1` and trims on `SIGUSR2`; the runs are in [memory-runs](memory-runs).

## Saved results

A copy of the report of each run worth keeping is in [load-results](load-results). Open its `report.html` in a browser; it needs the `data.js` beside it.

| Run | Bots | Messages | Deliveries | Latency p50 / p95 / p99 | Server CPU average / highest | Server memory when all in → end / highest | Result |
|---|---|---|---|---|---|---|---|
| [2026-11-05, 20 users](load-results/2026-11-05-20-users/report.html) | 20 of 20 | 390 | 7 021 of 7 021 | 1.4 / 2.7 / 3.2 ms | 0.2% / 2% | 16.8 → 16.9 MiB / 17.5 MiB | Clean |
| [2026-11-05, 60 users](load-results/2026-11-05-60-users/report.html) | 60 of 60 | 394 | 21 934 of 21 934 | 2.9 / 6.9 / 8.2 ms | 0.3% / 34.8% | 18.6 → 18.6 MiB / 22.4 MiB | Clean |
| [2026-11-18, 200 users, every 30 s, scheduled](load-results/2026-11-18-200-users-30s-scheduled/report.html) | 200 of 200 | 1 799 | 121 818 of 121 818 | 9.7 / 21.2 / 25.3 ms | 3.7% / 9.0% | – / 34.4 MiB | Clean |
| [2026-11-18, 200 users, every 30 s, polling](load-results/2026-11-18-200-users-30s-polling/report.html) | 200 of 200 | 1 808 | 126 087 of 126 087 | 10.6 / 23.2 / 27.6 ms | 3.8% / 8.0% | – / 34.0 MiB | Clean |
| [2026-11-18, 200 users, every 5 s, scheduled](load-results/2026-11-18-200-users-5s-scheduled/report.html) | 200 of 200 | 9 065 | 569 745 of 569 745 | 7.5 / 19.5 / 25.3 ms | 12.1% / 15.1% | – / 33.4 MiB | Clean |
| [2026-11-21, 300 users, a crowd of up to 150, 3 hours](load-results/2026-11-21-300-users-crowd-3h/report.html) | 300 of 300, 2 061 visits | 10 569 | 823 326 of 823 336 | 7.5 / 23.2 / 35.7 ms | 1.3% / 10.1% | – → 23.3 MiB / 28.3 MiB | Clean |
| [2026-11-18, 200 users, every 5 s, polling](load-results/2026-11-18-200-users-5s-polling/report.html) | 200 of 200 | 9 039 | 561 381 of 561 381 | 7.5 / 19.5 / 25.3 ms | 12.0% / 15.1% | – / 33.4 MiB | Clean |
| [2026-11-21, 100 users, 28 waves of 2 hours](load-results/2026-11-21-100-users-waves-2h/report.html) | 100 of 100, 2 800 visits | 1 240 | 120 138 of 120 138 | 9.7 / 25.3 / 32.8 ms | 0.6% / 12.0% | 24.5 → 21.9 MiB / 25.4 MiB | Clean |
| [2026-11-25, 100 users, old server (main), run 1](load-results/2026-11-25-100-users-refactor-old-1/report.html) | 100 of 100 | 2 696 | 256 927 of 256 927 | 9.7 / 30.0 / 35.7 ms | 9.9% / 16.1% | 25.5 → 22.1 MiB / 27.0 MiB | Clean |
| [2026-11-25, 100 users, new server (refactor), run 1](load-results/2026-11-25-100-users-refactor-new-1/report.html) | 100 of 100 | 2 696 | 256 928 of 256 928 | 9.7 / 27.6 / 35.7 ms | 10.1% / 18.0% | 26.9 → 21.3 MiB / 26.9 MiB | Clean |
| [2026-11-25, 100 users, old server (main), run 2](load-results/2026-11-25-100-users-refactor-old-2/report.html) | 100 of 100 | 2 696 | 256 925 of 256 925 | 9.7 / 27.6 / 35.7 ms | 10.5% / 17.1% | 22.6 → 19.4 MiB / 24.6 MiB | Clean |
| [2026-11-25, 100 users, new server (refactor), run 2](load-results/2026-11-25-100-users-refactor-new-2/report.html) | 100 of 100 | 2 696 | 256 926 of 256 926 | 9.7 / 27.6 / 35.7 ms | 10.5% / 20.2% | 26.8 → 21.4 MiB / 27.4 MiB | Clean |

The run of 2026-11-21 was `--scenario waves --users 100 --duration 7200s --join-window 20s --stay 2m --away 2m --settle-before 30s --settle-after 60s`: 28 waves of all the bots, with the room empty in the 28 valleys between them. The memory in the valleys stayed between 21.8 and 22.3 MiB (the line through the valleys after the third wave is flat), and the files and threads were 6 and 6 in each of them: the server keeps nothing of the 2 800 visits, each by a key of its own.

The run of 2026-11-21 with the crowd was `--scenario crowd --users 300 --duration 3h --max-present 150 --stay 20m --away 30s --abrupt 0.2 --min-gap 200ms --max-gap 300ms --settle-before 60s --settle-after 120s`: the room filled to about 70 in 10 minutes, drifted between 34 and 107, had surges to 135, and emptied to none in the last 15 minutes; 372 of the leaves were crashes or resets, and the server's log has no `Lost;...;no error` line. The 10 deliveries that did not arrive are of lines said just as the bot left, which is no fault.

The other runs ran with the defaults apart from `--users`: 20 minutes, 2-minute join window, 1–5 s between messages, seed 1. A person was also in the room from 127.0.0.1.

The runs of 2026-11-18 are the first of the 3 of their row in the table above, each of 5 minutes, with a 1-minute join window, half of the bots in private pairs, with notes (both gone from the generator since), the server on CPU 0 and the bots on CPUs 1 to 3 (and no person in the room). The server's memory is the highest, as the matrix keeps no other. What each shows: the two 30 s runs, 200 bots at the realistic rate (a message from each every 30 s, 400 a minute); the two 5 s runs, the same bots at the most the message limit lets through, with the reactor at 11% of its core.

What they show:
- With three times as many users the same messages go to three times as many receivers, and latency roughly doubles. It stays under 10 ms.
- Memory stays flat after the join: no sign of a leak in 18 minutes. With 60 bots it grows to 22.4 MiB while they join, then settles at 18.6 MiB.
- In the 60-user run the server's CPU went to 34.8% for one second, at 1:14, while bots were joining. Latency didn't move, and the next second it was back at 0. Its cause is unknown; a login's key exchange or another program on the machine are only hypotheses. Worth watching in later runs.

**The refactor, measured (2026-11-25).** The four runs of 2026-11-25 are 100 bots in one room, a message every 50–150 ms (about 10 a second), a chat of 5 minutes with a 1-minute join window and 1 minute before and after, the server on CPU 0 and the bots on CPUs 1 to 3, with the same generator against the old server (the `main` before the simplification, d0bd0ac, built apart) and the new one, in turn, twice each. Every run was clean, with 256 925 to 256 928 deliveries of as many expected. The latency is the same (p50 9.7 ms, p99 35.7 ms), and so are the wakeups (30.8 to 30.9 a second), the open files and threads (6 and 6) and the memory at the end (19 to 22 MiB). The server's CPU in the steady part is the same (about 10.3% on average of the two runs of each), within the spread between two runs of the same code (about 0.6 points). In the minute of the joins it was a little higher with the new server (5.2% against 3.9%), which fits that each newcomer is now shown the last 20 messages; this is a guess, from two runs each.

To add a run: copy its `report.html` and `data.js` into a new folder under `load-results`, named `<date>-<what differs>`, and add a row here.
