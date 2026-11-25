@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.staticCFunction
import libssh.ssh_disconnect
import libssh.ssh_event_add_fd
import libssh.ssh_event_add_session
import libssh.ssh_event_dopoll
import libssh.ssh_event_free
import libssh.ssh_event_new
import libssh.ssh_event_remove_fd
import libssh.ssh_event_remove_session
import libssh.ssh_get_fd
import libssh.ssh_is_connected
import libssh.ssh_session
import platform.posix.POLLIN
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val IDLE_SESSIONS = 20
private const val CHURNERS = 12
private const val ROUNDS = 700
private const val ROUNDS_BEFORE_ENDING = 3
private const val POLL_MS = 5

// What the program registers for a session that is still logging in: only the wake, as Poller.addFd(fd) does.
private val onReadable = staticCFunction { _: Int, _: Int, _: COpaquePointer? -> 0 }

/**
 * Whether libssh lets an idle, logged-in session go on when other connections come and go around it, in the order
 * the program's loop does things: poll, then accept the next client and register it, then free the sessions the poll
 * failed. This is the question, answered in `docs/architecture.md` ("What libssh tells of a lost connection"), about a user that did nothing and lost its connection when
 * another connection reset: the sessions here are the idle ones, and the others reset or shut down all the time.
 */
class SshEventChurnTest {
    private class Churner(val client: RawClient, val vanishes: Boolean) {
        var login: ServerLogin? = null
        var session: LoggedInSession? = null
        var fd = -1
        var roundsLoggedIn = 0
    }

    @Test
    fun `idle sessions stay connected while others reset and shut down and new ones log in`() {
        val random = Random(1)
        val server = LoopbackServer()
        val event = ssh_event_new() ?: error("ssh_event_new failed")
        val idleClients = List(IDLE_SESSIONS) { RawClient(server.port) }
        val idle = idleClients.map { server.logIn(it).also { session -> ssh_event_add_session(event, session.handle) } }
        val churners = mutableListOf<Churner>()
        val waitingToBeAccepted = ArrayDeque<Churner>()
        var ended = 0
        var polled = 0
        val failedIdle = mutableListOf<Int>()

        fun free(handle: ssh_session) {
            ssh_event_remove_session(event, handle)
            ssh_disconnect(handle)
            server.freeSession(handle)
        }

        repeat(ROUNDS) {
            // One new connection waits to be accepted at a time, so that each accepted session is known to be its client's.
            if (churners.size < CHURNERS && waitingToBeAccepted.isEmpty()) {
                val churner = Churner(RawClient(server.port), vanishes = random.nextBoolean())
                churners += churner
                waitingToBeAccepted += churner
            }
            churners.filter { it.session == null }.forEach { it.client.step() }

            ssh_event_dopoll(event, POLL_MS)
            polled++

            // As the program does after the poll: take in the next waiting client, then see to the ended ones.
            server.acceptSessionOrNull()?.let { handle ->
                val churner = waitingToBeAccepted.removeFirst()
                churner.fd = ssh_get_fd(handle)
                ssh_event_add_fd(event, churner.fd, POLLIN.toShort(), onReadable, null)
                churner.login = ServerLogin(handle)
            }
            for (churner in churners.filter { it.session == null && it.login != null }) {
                val session = churner.login?.step() ?: continue
                ssh_event_remove_fd(event, churner.fd)
                ssh_event_add_session(event, session.handle)
                churner.session = session
            }
            for (churner in churners.filter { it.session != null }) {
                churner.roundsLoggedIn++
                if (churner.roundsLoggedIn == 1) churner.client.send("hello\n")
                if (churner.roundsLoggedIn == ROUNDS_BEFORE_ENDING) {
                    if (churner.vanishes) churner.client.vanish() else churner.client.reset()
                    ended++
                }
            }
            for (churner in churners.filter { it.session != null && ssh_is_connected(it.session!!.handle) == 0 }) {
                free(churner.session!!.handle)
                churner.client.close()
                churners -= churner
            }
            idle.forEachIndexed { number, session -> if (ssh_is_connected(session.handle) == 0 && number !in failedIdle) failedIdle += number }
        }

        assertTrue(ended >= 100, "enough connections ended for the result to mean something: $ended of $polled rounds")
        assertEquals(emptyList(), failedIdle, "the idle sessions that libssh failed")

        churners.forEach { churner ->
            churner.session?.let { free(it.handle) }
            churner.client.close()
        }
        idle.forEach { free(it.handle) }
        ssh_event_free(event)
        idleClients.forEach(RawClient::close)
        server.close()
    }
}
