package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.LoginDropReason
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The log lines the logins leave. */
class ServerEventsTest {
    private val logLines = mutableListOf<String>()
    private val log = Log(output = { logLines += it })

    private fun events() = ServerEvents(log)

    private fun logged(): List<String> {
        log.close()
        runBlocking { log.drain() }
        return logLines
    }

    @Test
    fun `a dropped login is logged with its reason`() {
        events().onLoginDropped("203.0.113.7", LoginDropReason.TOO_MANY_AUTH_REQUESTS)
        val line = logged().single()
        assertTrue(line.endsWith(";DROP;;203.0.113.7;;;;TOO_MANY_AUTH_REQUESTS;"), line)
    }

    @Test
    fun `an error goes to the log as it is`() {
        events().onError("kex error: no common algorithm")
        assertTrue(logged().single().endsWith(";NOTE;;;;;;;kex error: no common algorithm"))
    }
}
