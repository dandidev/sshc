package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.LoginDropReason
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

/** The program's answers to the SSH server, and the log lines its logins leave. */
class ServerEventsTest {
    private val logLines = mutableListOf<String>()
    private val logQueue = LogQueue(output = { logLines += it })

    private fun events(maxConnections: Int = DEFAULT_MAX_CONNECTIONS) =
        ServerEvents(Admission(maxConnections), logQueue, clock = { Duration.ZERO })

    private fun logged(): List<String> {
        logQueue.close()
        runBlocking { logQueue.drain() }
        return logLines
    }

    @Test
    fun `a connection within the limits may start and leaves no line`() {
        assertTrue(events(maxConnections = 2).mayConnect("203.0.113.7", connectionsFromIp = 0, totalConnections = 1))
        assertEquals(emptyList(), logged())
    }

    @Test
    fun `a connection over the limit is refused and logged`() {
        assertFalse(events(maxConnections = 2).mayConnect("203.0.113.7", connectionsFromIp = 0, totalConnections = 2))
        val line = logged().single()
        assertTrue(line.endsWith(";Drop;TOO_MANY_CONNECTIONS;203.0.113.7"), line)
    }

    @Test
    fun `an authenticated user is logged with the clean nick`() {
        events().onAuthenticated("* a;b", "SHA256:abc")
        val line = logged().single()
        assertTrue(line.endsWith(";Connect;a_b;SHA256:abc"), line)
    }

    @Test
    fun `a dropped login is logged with its reason`() {
        events().onLoginDropped("203.0.113.7", LoginDropReason.TOO_MANY_AUTH_REQUESTS)
        val line = logged().single()
        assertTrue(line.endsWith(";Drop;TOO_MANY_AUTH_REQUESTS;203.0.113.7"), line)
    }

    @Test
    fun `an error goes to the log as it is`() {
        events().onError("kex error: no common algorithm")
        assertEquals(listOf("kex error: no common algorithm"), logged())
    }
}
