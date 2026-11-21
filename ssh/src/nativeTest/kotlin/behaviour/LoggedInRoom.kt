@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import libssh.ssh_disconnect
import libssh.ssh_event_add_session
import libssh.ssh_event_dopoll
import libssh.ssh_event_free
import libssh.ssh_event_new
import libssh.ssh_event_remove_session
import libssh.ssh_get_error
import libssh.ssh_is_connected

/**
 * A loopback server with [count] clients logged in, the server's sessions in one `ssh_event` as the program has its
 * chatting clients, so that a behaviour test starts from the state the program is in after the logins. Numbers count
 * from 0, in the order of the clients. It frees everything in order on [close]. Test thread only.
 */
internal class LoggedInRoom(count: Int) {
    val server = LoopbackServer()
    val clients: List<RawClient> = List(count) { RawClient(server.port) }
    val sessions: List<LoggedInSession> = clients.map { server.logIn(it) }
    val event = ssh_event_new() ?: error("ssh_event_new failed")

    init {
        sessions.forEach { ssh_event_add_session(event, it.handle) }
    }

    /** Waits in the event for at most [timeoutMs] milliseconds, and returns what `ssh_event_dopoll` returns. */
    fun poll(timeoutMs: Int = 200): Int = ssh_event_dopoll(event, timeoutMs)

    /** Whether libssh says the server's session numbered [number] is connected. */
    fun isConnected(number: Int): Boolean = ssh_is_connected(sessions[number].handle) != 0

    /** What libssh says of the last error of the server's session numbered [number], empty if it says nothing. */
    fun errorOf(number: Int): String = ssh_get_error(sessions[number].handle)?.toKString().orEmpty()

    /** Returns the numbers of the sessions that libssh no longer calls connected. */
    fun endedSessions(): List<Int> = sessions.indices.filterNot(::isConnected)

    /** Takes the sessions out of the event, frees them, the event, the clients and the server. */
    fun close() {
        sessions.forEach { ssh_event_remove_session(event, it.handle) }
        ssh_event_free(event)
        sessions.forEach {
            ssh_disconnect(it.handle)
            server.freeSession(it.handle)
        }
        clients.forEach(RawClient::close)
        server.close()
    }
}

/** Runs [test] with a [LoggedInRoom] of [count] clients, and closes it after. */
internal inline fun withLoggedInRoom(count: Int, test: (LoggedInRoom) -> Unit) {
    val room = LoggedInRoom(count)
    try {
        test(room)
    } finally {
        room.close()
    }
}
