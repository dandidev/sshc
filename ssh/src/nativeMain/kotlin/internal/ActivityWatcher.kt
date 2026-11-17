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
 * The one place the reactor waits, and the owner of libssh's shared `ssh_event`. A watched session also runs its
 * callbacks while waiting; a watched socket only wakes the loop. Reactor thread only.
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

    /** Waits until something is readable, for at most [timeoutMs] milliseconds; 0 doesn't wait, -1 waits as long as it takes. */
    fun waitForActivity(timeoutMs: Int) {
        ssh_event_dopoll(event, timeoutMs)
    }

    /** Frees the event; everything watched must have been taken out before. */
    fun close() {
        ssh_event_free(event)
    }
}

// Returning from the poll is all that's needed: the loop does the reading and accepting itself.
private val onReadable = staticCFunction { _: Int, _: Int, _: COpaquePointer? -> 0 }
