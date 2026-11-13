package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.LoginDropReason
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The log lines the logins leave. */
class ServerEventsTest {
    private val logLines = mutableListOf<String>()
    private val logQueue = LogQueue(output = { logLines += it })

    private fun events() = ServerEvents(logQueue)

    private fun logged(): List<String> {
        logQueue.close()
        runBlocking { logQueue.drain() }
        return logLines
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
