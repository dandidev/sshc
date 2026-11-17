# Load run

A realistic chat on this machine: one release server and a room of bots that talk for 20 minutes, while you watch from inside the room. It shows whether every message reaches everyone, how long it takes, and what the server uses in CPU and memory. It is not a stress test: the traffic stays at about 20 messages a minute however many bots there are.

The parameters and their limits are in [parameters.md](parameters.md#load-run), the code in `scripts/load.sh` and `src/nativeTest/kotlin/load/`.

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
- Bots join at random moments in the first 2 minutes, from 127.0.0.2 on, and stay until the end.
- Once two bots are in, a message goes out every 1–5 s at random: the next line of Toldi, first canto, from a randomly chosen bot. 15% of the bots write 60% of the messages, 25% only read, the rest write now and then.
- With `--private-share 0.2`, a fifth of the bots never write in the room, only privately to one partner each, in pairs. At a pair's first turn both say `hello` to each other, which opens their room and takes them out of `#main`, as the server does; they get no more room messages, and every later message of theirs is expected at the partner only, as text. They write as often as the occasional bots, so the total rate is as before. The `rooms` column counts the open pairs.
- No bot writes oftener than the server takes: a bot waits at least 1.25 s between its messages (`MIN_WRITE_INTERVAL`, a quarter more than the server's limit of one a second), and who may write is drawn from those who have waited. At first few bots are present, so the room is quieter during the joins than the pauses say, and that is as it should be. If the server still refuses a message for its limit, the summary says `refused by the server for its message limit: N` and the run is not clean.
- At the end the bots stop talking, wait 5 s for messages still on their way, and quit. Then the server stops: you see `* server shutting down`.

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
| `generator CPU %` | The bots' own process, to see that it doesn't limit the run |

**Result: CLEAN** means every bot joined, no connection was lost, and every message reached every bot that was in the room when it was sent: none missing, none twice and none out of order. Otherwise it says **PROBLEMS FOUND**, and the summary shows which count is wrong. `extra` is a message a bot got without being expected to, for example one sent just as it joined: this alone doesn't make a run unclean.

**When deliveries are missing**, the summary says who missed what, to look for what they have in common: how many messages were lost to every receiver and how many to some only; by receiver (with its role, the time the missed messages were sent, `one block` if it missed every message in that stretch and `scattered` if not, and the time it was first seen present); by sender; by text; by minute of the run; and the first five lines nobody expected (`extra`), as they came. The report data has them as arrays: `missingByReceiver`, `missingBySender`, `missingByText`, `missingByMinute`.

**report.html** shows the same figures for the whole run, in charts: bots in the room, messages per minute, latency, server CPU, server memory and generator CPU. Point at a chart to see the values at that second. Its data is in `data.js` next to it, and the server's output in `server.log`.

What to look for:
- Memory should stay flat once all the bots are in. Growing steadily for the whole run would point to a leak.
- Latency should stay in milliseconds. A rise together with CPU means the server is busy; a rise without it, that the machine is.
- A single CPU spike can come from another program on the machine. It only means something if it comes back.

## Comparing the two timings

The event loop can be timed in two ways, `ReactorMode.SCHEDULED` (it sleeps until a client signals or the next time in a schedule) and `ReactorMode.POLLING` (it also has every visit checked every 500 ms). Which one the server uses is the constant `REACTOR_MODE` in `Main.kt`; it is changed there and the server rebuilt, not given as an argument. `load.sh` builds the server each time, so to compare:

1. Run `./scripts/load.sh` with the constant at `SCHEDULED` and note the report's address.
2. Change the constant to `POLLING` and run it again; change it back after.
3. Compare the two reports, and repeat the pair at least once more, in turn: one run is not enough, as the same code has differed by as much as the two timings did (see [progress.md](progress.md)). Run them on the same machine, with nothing else heavy going on.

## Saved results

A copy of the report of each run worth keeping is in [load-results](load-results). Open its `report.html` in a browser; it needs the `data.js` beside it.

| Run | Bots | Messages | Deliveries | Latency p50 / p95 / p99 | Server CPU average / highest | Server memory when all in → end / highest | Result |
|---|---|---|---|---|---|---|---|
| [2026-11-05, 20 users](load-results/2026-11-05-20-users/report.html) | 20 of 20 | 390 | 7 021 of 7 021 | 1.4 / 2.7 / 3.2 ms | 0.2% / 2% | 16.8 → 16.9 MiB / 17.5 MiB | Clean |
| [2026-11-05, 60 users](load-results/2026-11-05-60-users/report.html) | 60 of 60 | 394 | 21 934 of 21 934 | 2.9 / 6.9 / 8.2 ms | 0.3% / 34.8% | 18.6 → 18.6 MiB / 22.4 MiB | Clean |

Both ran with the defaults apart from `--users`: 20 minutes, 2-minute join window, 1–5 s between messages, seed 1. A person was also in the room from 127.0.0.1.

What they show:
- With three times as many users the same messages go to three times as many receivers, and latency roughly doubles. It stays under 10 ms.
- Memory stays flat after the join: no sign of a leak in 18 minutes. With 60 bots it grows to 22.4 MiB while they join, then settles at 18.6 MiB.
- In the 60-user run the server's CPU went to 34.8% for one second, at 1:14, while bots were joining. Latency didn't move, and the next second it was back at 0. Its cause is unknown; a login's key exchange or another program on the machine are only hypotheses. Worth watching in later runs.

To add a run: copy its `report.html` and `data.js` into a new folder under `load-results`, named `<date>-<what differs>`, and add a row here.
