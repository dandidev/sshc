// Measurement shim, not part of the project: SIGUSR1 prints glibc's malloc figures of all arenas to stderr,
// SIGUSR2 calls malloc_trim(0) and prints them again. A helper thread does it, so no work runs in a signal handler.
#define _GNU_SOURCE
#include <malloc.h>
#include <pthread.h>
#include <signal.h>
#include <stdio.h>
#include <time.h>
#include <unistd.h>

static void report(const char *what) {
    struct mallinfo2 m = mallinfo2();
    struct timespec t;
    clock_gettime(CLOCK_REALTIME, &t);
    dprintf(2, "MSTAT %ld.%03ld %s arena_kib=%zu in_use_kib=%zu free_kib=%zu mmapped_kib=%zu releasable_top_kib=%zu\n",
            (long)t.tv_sec, t.tv_nsec / 1000000, what, m.arena / 1024, m.uordblks / 1024, m.fordblks / 1024,
            m.hblkhd / 1024, m.keepcost / 1024);
}

static void *watch(void *unused) {
    sigset_t set;
    sigemptyset(&set);
    sigaddset(&set, SIGUSR1);
    sigaddset(&set, SIGUSR2);
    for (;;) {
        int sig = 0;
        if (sigwait(&set, &sig) != 0) continue;
        if (sig == SIGUSR1) report("stats");
        if (sig == SIGUSR2) {
            report("before_trim");
            malloc_trim(0);
            report("after_trim");
        }
    }
    return NULL;
}

__attribute__((constructor)) static void start(void) {
    sigset_t set;
    sigemptyset(&set);
    sigaddset(&set, SIGUSR1);
    sigaddset(&set, SIGUSR2);
    pthread_sigmask(SIG_BLOCK, &set, NULL); // threads made later inherit this, so only the helper gets the signals
    pthread_t thread;
    pthread_create(&thread, NULL, watch, NULL);
    pthread_detach(thread);
}
