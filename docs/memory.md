# The server's memory: what RSS is, and why it does not go back

A technical note, written to understand one observation of the load runs: after a wave of users, the server's resident memory (RSS) comes down only part of the way to where it started, and after 3 hours of a changing crowd it was higher still. The question was whether that is a leak. This note explains, from the Linux side, what RSS counts, who allocates in this server, why freed memory stays resident, and how the two cases are told apart. What was measured is marked as such and kept apart from what is general knowledge; the measurements are in [what we measured](#what-we-measured).

## What was seen

| Run | Empty server before | After the users left |
|---|---|---|
| 100 bots, 28 waves over 2 hours (`2026-11-21-100-users-waves-2h`) | 13.2 MiB | 21.9 MiB, and the 28 valleys between waves 21.8 to 22.3 MiB with no trend |
| 300 bots, a crowd of up to 150 over 3 hours (`2026-11-21-300-users-crowd-3h`) | 13.2 MiB | 23.3 MiB; fitted to the number present, the RSS rose 1.7 MiB an hour |

So two things need explaining: the jump from about 13 to about 22 MiB after the first wave, which then stays; and the slow rise on top of it in the 3-hour crowd.

## 1. What RSS is

A process has a **virtual** address space and a **resident** part of it. The kernel hands out virtual address ranges cheaply, and gives them real pages (4 KiB each) only when the process first touches them (demand paging). **RSS** is the number of pages of the process that are in RAM now. It is not what the program asked for (`malloc` of 1 GiB that is never touched adds nothing), and it is not what the program still needs (a page that was touched stays resident until something takes it away).

`/proc/<pid>/status` splits it:

- `RssAnon`: anonymous pages, the memory of the heap, the stacks, and everything `mmap`ed without a file. This is what the program's own data costs.
- `RssFile`: pages of files mapped in: the program's code and the shared libraries (`libssh`, `libcrypto`, `libc`). They are loaded page by page as the code runs, are shared with other processes, and the kernel can drop them when memory is short because they can be read again.
- `RssShmem`: shared memory (here a small constant).

`/proc/<pid>/smaps` gives the same for each mapping, and `smaps_rollup` the totals, with `Pss` (the process's proportional share of pages shared with others). The kernel does not take back anonymous pages of a running process on its own while there is enough memory: nothing "ages out" a page that is simply unused. Memory comes back to the system only when the process **gives it back**: by `munmap`, by shrinking the heap (`brk`), or by telling the kernel a range is not needed (`madvise(MADV_DONTNEED)` or `MADV_FREE`). `free()` in a program does none of these by itself.

## 2. Who allocates in this server

The server is one process of 7 threads (the reactor, the log thread, the main thread and the runtime's own). Its memory comes from three places:

1. **glibc's `malloc`**, used by libssh (sessions, channels, packet buffers, key exchange and cipher state), by OpenSSL (`libcrypto`, which libssh uses for the cryptography), and by libc itself.
2. **The Kotlin/Native runtime's heap**, where every Kotlin object lives (the chat's users and rooms, the visits, the input and output queues, strings, `ByteArray`s). Kotlin/Native has its own allocator and a garbage collector, and gets its pages from the kernel with `mmap`, not from `malloc`.
3. **Thread stacks** (8 MiB of virtual space each, but only the touched part is resident), and the program's own data segments.

An idle server was measured with the tool below: RSS 13.7 MiB, of which `RssAnon` 5.9 MiB, `RssFile` 6.5 MiB (the libraries) and `RssShmem` 1.3 MiB; of the anonymous part, glibc's `malloc` held about 1 MiB (arena 968 KiB, 460 KiB in use), so most of it is the Kotlin/Native heap and the stacks. That is the reason the answer to "why does it not shrink" cannot be only about `malloc`.

## 3. Why freed memory stays resident

### glibc `malloc` (ptmalloc2)

- **Arenas.** The main thread allocates from the *main arena*, a heap grown with `brk`. Other threads get *thread arenas*, which are `mmap`ed heaps of up to 64 MiB each (the limit is 8 arenas per core on 64-bit, here 64). A thread keeps using its arena.
- **Bins.** `free(p)` does not hand `p` to the kernel. It puts the chunk in a size-segregated free list (a *bin*), and joins it with free neighbours; the next `malloc` of that size takes it from there. The pages stay resident, now holding free chunks. This is the main reason RSS stays high after the load is gone: the memory is *free for the program, not for the system*. A small per-thread cache (`tcache`, up to 7 chunks per size) and the *fastbins* hold even more chunks back.
- **Trimming happens only at the top.** The heap is returned to the kernel only when the free space at its *top* exceeds `M_TRIM_THRESHOLD` (128 KiB by default, and adjusted dynamically). A single long-lived chunk near the top of the heap pins every free page below it. That is **fragmentation**: the memory is free, the pages are resident, the allocator cannot hand them back as a whole.
- **Large chunks use `mmap`** (above `M_MMAP_THRESHOLD`, 128 KiB at first) and are returned with `munmap` on `free`, but the threshold *rises* each time such a chunk is freed (up to 32 MiB), so after some time big buffers also come from the heap and stay.
- **`malloc_trim(0)`** walks all arenas and releases the free whole pages inside the bins with `madvise(MADV_DONTNEED)`. After it, RSS shows how much of the retained memory was only free chunks.

Knobs, as environment variables: `MALLOC_ARENA_MAX` (fewer arenas, less fragmentation across threads), `MALLOC_TRIM_THRESHOLD_`, `MALLOC_TOP_PAD_`, `MALLOC_MMAP_THRESHOLD_`; in newer glibc `GLIBC_TUNABLES=glibc.malloc.trim_threshold=...`.

### Kotlin/Native

The Kotlin/Native memory manager (since 1.7.20 the new one, with the custom allocator the default since 1.9.20) allocates objects in its own pages and frees them with a concurrent mark-and-sweep garbage collector that does not compact. Consequences that follow from that design: (1) a garbage object is freed only when a collection runs, which is scheduled by allocation volume and by a timer, so the memory of a finished wave is not freed the instant the users leave; (2) freed space inside a page is reused by later objects, so the heap's *size* follows the highest live set it had (its high-water mark), and a page returns to the kernel only if it is wholly free and the allocator decides to give it back; (3) a few objects that stay alive in a page keep the page resident. The details of when this allocator returns pages are the runtime's, not documented to the byte; here they are inferred from the mappings and the trim experiments, not from the runtime's source.

### Mapped library code

`RssFile` grows when code is first used: the first connection runs the key exchange and cipher code of libssh and OpenSSL for the first time and pages it in. It stays until the kernel needs the memory. Part of the first jump from 13 to 22 MiB is code and data that was simply not yet touched on an idle server.

## 4. What one connection costs

A connection holds a libssh session (key exchange state, cipher contexts, packet and channel buffers), OpenSSL objects behind it, and on the Kotlin side a `Visit`, a `User`, an input queue, an output queue and the strings and lines being worked on. The 3-hour run's fit gives about 0.048 MiB (49 KiB) for each bot present. 150 present bots are therefore about 7 MiB, and the first wave raises the *high-water mark* of both allocators to that.

## 5. A leak, or retention?

The two look the same in RSS and differ in what is *in use*:

- A **leak** is memory the program no longer references and cannot free. Run the same load shape again and again: the *in-use* bytes rise from cycle to cycle, and so does what stays resident after `malloc_trim`.
- **Retention** is memory the allocator holds free for reuse. The *in-use* bytes return to the baseline each cycle, the RSS stays at the high-water mark and does not grow with more cycles of the same shape, and `malloc_trim` (for the glibc part) gives a good part of it back.

So the evidence to collect is: the glibc figures *in use* and *free* (`mallinfo2`), RSS before and after `malloc_trim`, the anonymous mappings (`smaps`) and their change from cycle to cycle, and the trend over many cycles of a constant shape. A longer run of a rising crowd cannot tell them apart by itself, because the high-water mark rises with the peak of each stretch.

## What we measured

All with glibc 2.44, libssh 0.12.2, Kotlin 2.3.20, the release server on 8 cores, the tool of `scripts/memory/measure.sh`; the logs of the runs are in [`docs/memory-runs`](memory-runs). In each valley the room had been empty for 45 s when the server was asked to trim; "before" and "after" are RSS read just before and 3 s after `malloc_trim(0)`.

### An idle server

RSS 13.7 MiB: `RssAnon` 5.9, `RssFile` 6.5, `RssShmem` 1.3; 7 threads. glibc: arena 968 KiB, 460 KiB in use. So the idle anonymous memory is mostly *not* glibc's.

### Waves of 100 bots (three waves, 90 s in the room, 150 s out)

| Valley | RSS before trim | RSS after trim | Trim gave back | glibc in use | glibc free (and resident) |
|---|---|---|---|---|---|
| 1 | 22.5 MiB | 19.2 MiB | 3.3 MiB | 0.84 MiB | 4.4 MiB |
| 2 | 22.1 MiB | 18.9 MiB | 3.2 MiB | 0.84 MiB | 4.4 MiB |
| 3 | 22.2 MiB | 19.1 MiB | 3.1 MiB | 0.85 MiB | 4.4 MiB |

Where the 22.2 MiB of a valley sit, against 13.7 MiB when idle:

- `RssFile` 7.1 MiB (idle 6.5): +0.6 MiB of library code paged in by the first connection. It stays; the kernel can drop it under pressure.
- glibc *in use* 0.84 MiB (idle 0.46): what the connections left that is really alive.
- glibc *free but resident* 3.2 to 3.3 MiB: the biggest single piece, in one thread arena (a 4.2 MiB mapping at a 64 MiB boundary, 4.0 MiB resident before the trim and 0.8 MiB after). The chunks are free, the pages are resident, `free()` never gave them back. `malloc_trim` did, and the RSS fell by exactly that.
- The rest of the anonymous memory, about 10 MiB, lies outside glibc's arenas (unnamed mappings of 0.4 to 2.2 MiB, which the trim does not change): the Kotlin/Native heap and the stacks. About 5 MiB of it is more than when idle. Part of the runtime's heap does come back by itself between the peak and the valley (a region of 6.0 MiB at the peak had shrunk by about 3.8 MiB in the valley), so the allocator does release pages, only not all.

**No leak shows in the three cycles:** glibc's in-use bytes are the same in every valley (0.84 MiB), the RSS in the valleys has no trend (22.5, 22.1, 22.2) and neither has the RSS after the trim (19.2, 18.9, 19.1).

### The number of arenas does not matter (`MALLOC_ARENA_MAX=1`)

Everything in one arena (the main one, on `brk`): the same valleys, 21.9 to 22.4 MiB before the trim and 18.8 to 19.2 MiB after it; glibc keeps 3.9 to 4.0 MiB free and resident, as before. So it is not the thread arenas that hold the memory; it is the way the allocator keeps free chunks of a heap whose top is not free.

### The retained memory follows the peak (150 bots instead of 100)

| | 100 bots | 150 bots |
|---|---|---|
| RSS in the valleys, before the trim | 22.1 to 22.5 MiB | 23.8 to 24.2 MiB |
| RSS in the valleys, after the trim | 18.9 to 19.2 MiB | 18.7 to 19.3 MiB |
| glibc arena / free in the valleys | 5.2 / 4.4 MiB | 7.2 / 6.3 MiB |
| glibc in use | 0.84 MiB | 0.84 MiB |

The memory glibc holds free grows with the highest number of connections there had been (about 0.04 MiB for each bot at the peak, close to the 0.048 MiB fitted for a connection in the 3-hour run), while what is alive and what is left after the trim do not. That is a **high-water mark**: the allocator is as large as its biggest moment and does not shrink back.

### What this says of the earlier runs

- **13 to about 22 MiB after the first wave** is the sum above: library code paged in (0.6), glibc's retained free chunks (about 3 to 4), the Kotlin/Native heap and its pages (about 5) and what is alive (0.4). None of it is growing from wave to wave: the 2-hour waves run (28 valleys) is flat for that reason.
- **The 23.3 MiB at the end of the 3-hour crowd** fits the peak: the valley RSS is 22.2 MiB at a peak of 100 and 24.0 at 150, and the crowd's highest was 135, which gives about 23.5 MiB. The rise of 1.7 MiB an hour that was fitted to the run follows the rising peaks of its surges (the highest, 135, came at 2 hours), which is the high-water mark again, not a leak.

### The 3-hour crowd, measured the same way

The same run as before (300 bots, up to 150 present, 2 061 visits, 372 crashes or resets; clean, no `Lost;...;no error`), with the server asked for glibc's figures every 20 s and trimmed three times: at 93 present, at 119 present, and at 3 present, when the crowd had nearly gone. (The tool adds a thread, so the server has 7 threads instead of 6.)

| glibc, through the run | in use | free | arena (its size) |
|---|---|---|---|
| idle, at the start | 0.5 MiB | 0.6 MiB | 1.1 MiB |
| 15 minutes in, 60 present | 3.9 MiB | 0.7 MiB | 4.6 MiB |
| 75 minutes in | 4.6 MiB | 0.8 MiB | 5.3 MiB |
| 120 minutes in, the surge to 135 | 5.3 MiB | 0.6 MiB | 5.9 MiB |
| 135 minutes in | 4.2 MiB | 2.2 MiB | 6.4 MiB |
| the end, room empty | 0.9 MiB | 5.5 MiB | 6.4 MiB |

| Trim | present | RSS before | RSS after |
|---|---|---|---|
| 1 | 93 | 25.8 MiB | 26.0 MiB |
| 2 | 119 | 27.2 MiB | 27.2 MiB |
| 3 | 3 (the crowd had nearly gone) | 24.2 MiB | **20.4 MiB** |
| the empty room | 0 | 19.5 MiB | 19.2 MiB |

What it shows:

- glibc's *in-use* bytes follow the crowd (0.5, up to 5.3 MiB, back to 0.9 MiB when it left): what is alive is released. The *arena* only grew, in steps with the peaks (4.6, 5.3, 5.9, 6.4 MiB), and did not come down: the high-water mark. At the end 5.5 of its 6.4 MiB were free.
- A trim **under load gives nothing** (trims 1 and 2): the free chunks are being reused at once, the arena holds only 0.4 to 0.6 MiB free. The retention shows only when the load falls, and then one trim gives back what is held (3.8 MiB at trim 3).
- **The floor did not rise:** 19.2 MiB after 3 hours, 2 061 visits and 372 crashes, against 18.9 to 19.3 MiB after the 3 waves (300 visits) of the 100- and 150-bot runs; at most 0.3 MiB, inside the spread of those runs.
- **The 23.3 MiB at the end of the first 3-hour run** was this same state without the trim (19.2 MiB plus about 4 MiB of glibc's retained free chunks, of which trim 3 returned 3.8 MiB).

## What this means for the work

1. **RSS is the wrong figure for "the server gave back what it took".** It follows the allocator's high-water mark, which follows the highest number of connections there ever was. Two runs can be compared by RSS only if their peaks are equal (the waves runs are; a crowd is not). For a crowd, compare what does not depend on the peak: the files and the threads (exact), glibc's in-use bytes in a quiet moment (0.84 to 1.0 MiB in every run here), and the floor after a trim (19 MiB in every run here).
2. **There is no leak at the resolution of these runs:** 0.3 MiB over 3 hours, which is 0.1 MiB an hour, the limit that was set for the waves run. The earlier reading of 1.7 MiB an hour came from the rising peaks of the crowd.
3. **It costs little, and no action is needed now:** about 0.04 MiB for each bot at the peak is held after, so 150 users hold about 6 MiB, and 300 users would hold 12. If memory ever mattered, the options, from cheapest: nothing; calling `malloc_trim(0)` from the program when the room has gone quiet (a libc call, it takes the arenas' locks while it walks them; its cost was not measured); a different allocator that returns memory eagerly, by `LD_PRELOAD` (jemalloc, mimalloc; not tried). `MALLOC_ARENA_MAX` was tried and does not help.
4. **What is not known:** the part of the anonymous memory outside glibc's arenas, about 5 MiB above an idle server (the Kotlin/Native heap and the stacks), was not taken apart into what is alive and what is retained; the runs say only that it does not grow with the peak (the same after the trim at 100 and at 150 bots) and not with time (the floor). To take it apart: a test build that calls the collector (`kotlin.native.runtime.GC.collect()`) in a quiet moment and reads the mappings again. One machine, one libc (2.44) and one Kotlin version (2.3.20) were measured.

## Tools

- `/proc/<pid>/status`, `smaps`, `smaps_rollup`: the split of RSS and the mappings.
- `mallinfo2()`, `malloc_stats()`, `malloc_trim(0)`: glibc's own numbers and the test of retention. For a running server without changing it, a small `LD_PRELOAD` library with a helper thread that answers `SIGUSR1` (print) and `SIGUSR2` (trim, print) was used: [`scripts/memory/mstat.c`](../scripts/memory/mstat.c), driven by [`scripts/memory/measure.sh`](../scripts/memory/measure.sh). Nothing runs in a signal handler.
- `valgrind --tool=massif`, `heaptrack`: who allocated what (slow; for an answer to *which code*).
- `pmap -x <pid>`: the mappings in one table.

## Further reading

- `man 5 proc` (the fields of `status` and `smaps`): https://man7.org/linux/man-pages/man5/proc.5.html
- The kernel's description of `/proc`: https://docs.kernel.org/filesystems/proc.html
- `man 3 mallopt` (the tunables) and `man 3 malloc_trim`: https://man7.org/linux/man-pages/man3/mallopt.3.html, https://man7.org/linux/man-pages/man3/malloc_trim.3.html
- glibc's own description of its allocator: https://sourceware.org/glibc/wiki/MallocInternals
- Kotlin/Native memory management: https://kotlinlang.org/docs/native-memory-manager.html
