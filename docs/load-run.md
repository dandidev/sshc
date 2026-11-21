# Load run

A realistic chat on this machine: one release server and a room of bots that talk for 20 minutes, while you watch from inside the room. It shows whether every message reaches everyone, how long it takes, and what the server uses in CPU and memory. On its own it is not a stress test: the traffic stays at about 20 messages a minute however many bots there are. [`scripts/load-matrix.sh`](#comparing-the-two-timings) makes the traffic grow with the bots.

The parameters and their limits are in [parameters.md](parameters.md#load-run), the code in `scripts/load.sh` and `src/nativeTest/kotlin/load/`.

**How the run is built.** What each bot does is a script, written in a Kotlin DSL (`client("alice") { waitUntil(...); connect(); say("..."); sayPrivately("bob", "..."); quit() }`), and a run plays a scenario, a set of such scripts. `persona/` makes the scripts of a run from the options (talkers, occasional users, readers, private pairs, notes). `client/` steps one script as time passes over the bot's keyboard (what it types) and link (the connection), `model/` works out who is in which room and what should arrive in the main room, and `LoadRunner` is only the clock and the loop. A scenario is chosen by name with `--scenario` (`SCENARIOS` in `persona/Scenarios.kt`: `chat`, the default, `waves` and `crowd`); a new one is a function that returns a `Scenario` and a new entry in that table. A hand-written scenario also goes in as the `scenario` argument of `LoadRunner`.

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
- With `--private-share 0.2`, a fifth of the bots never write in the room, only privately to one partner each, in pairs. At a pair's first turn both say `hello` to each other, which opens their room and takes them out of `#main`, as the server does; they get no more room messages, and every later message of theirs is expected at the partner only, as text. They write as often as the occasional bots, so the total rate is as before. The `rooms` column counts the open pairs.
- With `--notes 0.3` (needs private bots), 30% of the occasional bots' messages are notes instead: a private message to one of the private bots, whom the sender doesn't talk to otherwise. The server takes the sender into that room, so it sends `/go #main` at once and is expected to hear nothing from the room until the server says it is back (`* you are in #main`); the room's last messages that come with it are not counted again. The one written to gets only the notice `* @name wrote to you`; the run counts the line as a private line sent and checks nothing of it. A bot writes to at most 10 different bots, the server's limit of private rooms per user.
- No bot writes oftener than the server takes: a bot waits at least 1.25 s between its messages (`MIN_WRITE_INTERVAL`, a quarter more than the server's limit of one a second), and who may write is drawn from those who have waited. At first few bots are present, so the room is quieter during the joins than the pauses say, and that is as it should be. If the server still refuses a message for its limit, the summary says `refused by the server for its message limit: N` and the run is not clean.
- With `--stay` the bots leave and come back, each for about the stay and then away for about `--away`; with `--abrupt` some of the leaves are a crash (the connection just ends) or a reset, and the server then keeps the user for its grace period, during which others can still write to it and the one in a room with it is not back in `#main`: the run models that. The report shows `visits` and, at the end, the same check of what the server gave back, with the quits, crashes and resets of the whole run behind it. A server that kept a file or a thread of a visit shows as `NOT RELEASED`.
- At the end the bots stop talking, wait 5 s for messages still on their way, and quit. The server keeps running 2 minutes more (`--settle-after`), with a row each second, and the summary compares its open files and threads with those before the bots came: `after the quits: files 6 -> 6, threads 6 -> 6, memory 17.9 -> 22.9 MiB`. More files or threads than before make the run **NOT RELEASED**, and so not clean; memory is only shown, as the allocator may keep it. Then the server stops: you see `* server shutting down`. A run stopped early skips this wait and the check.

## Reading the result

**Status line**, once a second in terminal 1:

| Column | Meaning |
|---|---|
| `time` | Since the start |
| `bots` | Bots in the room |
| `msgs` | Messages sent so far, private ones included |
| `rooms` | Private rooms opened so far (0 without `--private-share`) |
| `msg/min` | Messages in the last minute |
| `p50 ms`, `p95 ms` | Delivery latency in the last minute: from sending to arriving at a bot |
| `CPU %` | The server process; 100% is one core. The resolution is 1%, so at low load the values jump between 0 and 2 |
| `thread %` | The server's busiest thread, in practice the reactor |
| `RSS MiB` | The server's resident memory |
| `files` | The server's open files and sockets: about one per bot, plus a few |
| `threads` | The server's threads |
| `wake/s` | How often a server thread went to sleep by itself and was woken, per second, summed over its threads (voluntary context switches): how often the loop wakes |
| `generator CPU %` | The bots' own process, to see that it doesn't limit the run |

**Result: CLEAN** means every bot joined, no connection was lost, and every message reached every bot that was in the room when it was sent: none missing, none twice and none out of order. Order means what the server can promise: two bots never see two room messages in opposite orders (two bots writing at once may be taken in either order, so the order the generator sent them in is no measure), and each bot's own messages arrive in the order it sent them. What was still on its way to a bot that went to a private room or quit is shown apart (`not arrived because the bot left`) and is no fault; if it arrives after all it counts as delivered. Otherwise it says **PROBLEMS FOUND**, and the summary shows which count is wrong. What is said in private rooms is not checked: the summary only counts the private lines sent (`private lines sent, not checked`), so that a run shows the pairs did talk. A line a bot got without being expected to, for example one sent just as it joined, is ignored.

**When deliveries are missing**, the summary says who missed what, to look for what they have in common: how many messages were lost to every receiver and how many to some only; by receiver (with its role, the time the missed messages were sent, `one block` if it missed every message in that stretch and `scattered` if not, and the time it was first seen present); by sender; by text; by minute of the run; and, if lines came twice, the first five of them (`duplicates, first 5`). The report data has them as arrays: `missingByReceiver`, `missingBySender`, `missingByText`, `missingByMinute`.

**report.html** shows the same figures for the whole run, in charts: bots in the room, messages per minute, latency, server CPU, wakeups and preemptions (the times the kernel took the CPU from a server thread), files and threads, server memory and generator CPU. Point at a chart to see the values at that second. Its data is in `data.js` next to it, the server's output in `server.log`, and `figures.txt` has the means and highest values of the figures after the joins, one per line, which the matrix script reads.

What to look for:
- Memory should stay flat once all the bots are in. Growing steadily for the whole run would point to a leak.
- Latency should stay in milliseconds. A rise together with CPU means the server is busy; a rise without it, that the machine is.
- A single CPU spike can come from another program on the machine. It only means something if it comes back.

## Comparing the two timings

The event loop can be timed in two ways, `ReactorMode.SCHEDULED` (it sleeps until a client signals or the next time in a schedule) and `ReactorMode.POLLING` (it also has every visit checked every 500 ms). Which one the server uses is the constant `REACTOR_MODE` in `Main.kt`; it is changed there and the server rebuilt, not given as an argument. `scripts/load-matrix.sh` does this for both and runs them at several numbers of bots:

```
./scripts/load-matrix.sh                                    # 10, 50, 100 and 200 bots, 3 runs of 5 minutes for each timing
./scripts/load-matrix.sh --users "200" --user-interval 5    # more traffic per bot
```

- It builds the server twice, changing `REACTOR_MODE` in `Main.kt` and putting it back at the end; it refuses to start if `Main.kt` has changes.
- Half of the bots talk privately in pairs and 30% of the others' messages are notes (`--private-share 0.5 --notes 0.3`); the traffic grows with the bots: each writes on average once in `--user-interval` seconds (default 30). A talker writes 4 times that rate, so about 5 s is the least the server's message limit lets through, and the generator refuses less.
- The server runs on CPU 0 and the bots on CPUs 1 to 3 (`SSHC_SERVER_CPUS`, `SSHC_GENERATOR_CPUS`, as `taskset -c` takes them), so that the bots don't take the server's CPU and the server's own CPU shows when it is full.
- The two timings take turns in each round, and the table (`build/load/matrix-<time>/table.md`) gives the median over the runs of each figure of `figures.txt`, with how many runs were clean. One run is not enough: the same code has differed by as much as the two timings did (see [progress.md](progress.md)).
- Nothing heavy may run on the machine meanwhile, and it must not sleep: under `systemd-inhibit` the open files limit is 1024, so `load.sh` raises it to the hard limit.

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

The run of 2026-11-21 was `--scenario waves --users 100 --duration 7200s --join-window 20s --stay 2m --away 2m --settle-before 30s --settle-after 60s`: 28 waves of all the bots, with the room empty in the 28 valleys between them. The memory in the valleys stayed between 21.8 and 22.3 MiB (the line through the valleys after the third wave is flat), and the files and threads were 6 and 6 in each of them: the server keeps nothing of the 2 800 visits, each by a key of its own.

The run of 2026-11-21 with the crowd was `--scenario crowd --users 300 --duration 3h --max-present 150 --stay 20m --away 30s --abrupt 0.2 --min-gap 200ms --max-gap 300ms --settle-before 60s --settle-after 120s`: the room filled to about 70 in 10 minutes, drifted between 34 and 107, had surges to 135, and emptied to none in the last 15 minutes; 372 of the leaves were crashes or resets, and the server's log has no `Lost;...;no error` line. The 10 deliveries that did not arrive are of lines said just as the bot left, which is no fault.

The other runs ran with the defaults apart from `--users`: 20 minutes, 2-minute join window, 1–5 s between messages, seed 1. A person was also in the room from 127.0.0.1.

The runs of 2026-11-18 are the first of the 3 of their row in the matrix above, each of 5 minutes, with a 1-minute join window, half of the bots in private pairs, notes, the server on CPU 0 and the bots on CPUs 1 to 3 (and no person in the room). The server's memory is the highest, as the matrix keeps no other. What each shows: the two 30 s runs, 200 bots at the realistic rate (a message from each every 30 s, 400 a minute); the two 5 s runs, the same bots at the most the message limit lets through, with the reactor at 11% of its core.

What they show:
- With three times as many users the same messages go to three times as many receivers, and latency roughly doubles. It stays under 10 ms.
- Memory stays flat after the join: no sign of a leak in 18 minutes. With 60 bots it grows to 22.4 MiB while they join, then settles at 18.6 MiB.
- In the 60-user run the server's CPU went to 34.8% for one second, at 1:14, while bots were joining. Latency didn't move, and the next second it was back at 0. Its cause is unknown; a login's key exchange or another program on the machine are only hypotheses. Worth watching in later runs.

To add a run: copy its `report.html` and `data.js` into a new folder under `load-results`, named `<date>-<what differs>`, and add a row here.
