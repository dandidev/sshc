@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import libssh.ssh_channel_write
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
    val event = ssh_event_new() ?: error("ssh_event_new failed")
    private val allClients = mutableListOf<RawClient>()
    private val allSessions = mutableListOf<LoggedInSession>()

    /** The clients, in the order they logged in. */
    val clients: List<RawClient> get() = allClients

    /** The server's sessions, in the order of the clients. */
    val sessions: List<LoggedInSession> get() = allSessions

    init {
        repeat(count) { joinLater() }
    }

    /** Logs in one more client, puts the server's session in the event, and returns its number; no poll follows, as when a user has just joined. */
    fun joinLater(): Int {
        val client = RawClient(server.port)
        val session = server.logIn(client)
        ssh_event_add_session(event, session.handle)
        allClients += client
        allSessions += session
        return allSessions.lastIndex
    }

    /** Writes [text] to the channel of the session numbered [number] with `ssh_channel_write`, and returns what that returns. */
    fun write(number: Int, text: String = "* someone left\r\n"): Int {
        val bytes = text.encodeToByteArray()
        return bytes.usePinned { ssh_channel_write(sessions[number].channel, it.addressOf(0), bytes.size.convert()) }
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
