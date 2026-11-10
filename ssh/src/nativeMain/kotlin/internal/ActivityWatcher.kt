@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.internal

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.staticCFunction
import libssh.ssh_event_add_fd
import libssh.ssh_event_add_session
import libssh.ssh_event_dopoll
import libssh.ssh_event_free
import libssh.ssh_event_new
import libssh.ssh_event_remove_fd
import libssh.ssh_event_remove_session
import libssh.ssh_session
import platform.posix.POLLIN

/**
 * The one place the reactor waits: libssh's shared `ssh_event`, which watches sockets and whole sessions.
 *
 * It owns the native event, so that nothing else has to know how it is made or freed. Watching a whole
 * session also runs that session's callbacks while waiting; watching only a socket just wakes the loop.
 * Reactor thread only.
 */
internal class ActivityWatcher {
    private val event = ssh_event_new() ?: error("ssh_event_new failed")

    /** Wakes [waitForActivity] when [fd] becomes readable. */
    fun watch(fd: Int) {
        ssh_event_add_fd(event, fd, POLLIN.toShort(), onReadable, null)
    }

    /** Stops watching [fd]. */
    fun unwatch(fd: Int) {
        ssh_event_remove_fd(event, fd)
    }

    /** Serves [session] while waiting, running its callbacks. */
    internal fun watch(session: ssh_session) {
        ssh_event_add_session(event, session)
    }

    /** Stops serving [session]. */
    internal fun unwatch(session: ssh_session) {
        ssh_event_remove_session(event, session)
    }

    /** Waits until something is readable, or for at most [timeoutMs] milliseconds; 0 doesn't wait. */
    fun waitForActivity(timeoutMs: Int) {
        ssh_event_dopoll(event, timeoutMs)
    }

    /** Frees the event. Everything watched must have been taken out before. */
    fun close() {
        ssh_event_free(event)
    }
}

// Returning from the poll is all that's needed: the loop does the reading and accepting itself.
private val onReadable = staticCFunction { _: Int, _: Int, _: COpaquePointer? -> 0 }
