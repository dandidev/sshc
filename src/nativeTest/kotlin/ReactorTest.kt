package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Chat
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

/** The event loop round by round, against a fake server: no libssh, no sockets, no timing. */
class ReactorTest {
    private val server = FakeSshServer()
    private val logLines = mutableListOf<String>()
    private val logQueue = LogQueue(output = { logLines += it })

    private fun run() {
        val reactor = Reactor(
            Chat(), server, logQueue,
            clock = { Duration.ZERO },
            tryConsumeShutdownRequest = server::tryConsumeShutdownRequest,
        )
        reactor.run()
    }

    private fun logged(): List<String> {
        logQueue.close()
        runBlocking { logQueue.drain() }
        return logLines
    }

    @Test
    fun `a client whose login is done joins the chat in that round`() {
        val alice = FakeSshClient("alice")
        server.rounds += { server.loggedIn += alice }
        server.rounds += { assertTrue("Welcome" in alice.takeSentText(), "welcomed in the first round") }
        run()
        assertTrue(alice.isListenedTo)
    }

    @Test
    fun `a client with a name the chat refuses is told why and dropped`() {
        val hostile = FakeSshClient("ali\u0007ce", clientIp = "203.0.113.9")
        server.rounds += { server.loggedIn += hostile }
        run()
        assertTrue(hostile.takeSentText().contains(DropReason.INVALID_NAME.userMessage!!))
        assertEquals(1, hostile.closeStatus)
        assertTrue(hostile.isClosed)
        assertFalse(hostile.isListenedTo, "never a connection")
        assertTrue(logged().any { it.endsWith(";Drop;INVALID_NAME;203.0.113.9") }, "$logLines")
    }

    @Test
    fun `what a client sends is served in the round it arrives`() {
        val alice = FakeSshClient("alice")
        val bob = FakeSshClient("bob", clientIp = "203.0.113.8")
        server.rounds += { server.loggedIn += alice; server.loggedIn += bob }
        server.rounds += { bob.takeSentText(); alice.clientSends("hello\r") }
        server.rounds += { assertTrue("hello" in bob.takeSentText(), "bob sees it in the same round") }
        run()
    }

    @Test
    fun `a shutdown tells the chatting users and closes every connection`() {
        val alice = FakeSshClient("alice")
        server.rounds += { server.loggedIn += alice }
        server.rounds += { alice.takeSentText() }
        run()
        assertTrue(alice.takeSentText().contains("server shutting down"))
        assertTrue(alice.isClosed)
    }

    @Test
    fun `the reactor doesn't wait while the server has more login work`() {
        server.rounds += { server.hasMoreLoginWork = true }
        server.rounds += { server.hasMoreLoginWork = false }
        server.rounds += {}
        run()
        assertEquals(listOf(HOUSEKEEPING_INTERVAL_MS.toInt(), 0, HOUSEKEEPING_INTERVAL_MS.toInt()), server.timeouts.take(3))
    }
}
