package io.github.dandidev.sshc

import kotlin.test.BeforeTest
import io.github.dandidev.sshc.ssh.Buffer
import io.github.dandidev.sshc.ssh.SshEvent
import io.github.dandidev.sshc.ssh.WAIT_WITHOUT_LIMIT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

// A time that a periodic check would have taken; the reactor has none, so only an event may end a visit.
private val TIME_FOR_A_CHECK = 500.milliseconds

/** The event loop round by round, against a fake server: no libssh, no sockets, no timing. */
class EventLoopTest {
    private val server = FakeSshServer()
    private val logLines = mutableListOf<String>()
    private var now = Duration.ZERO

    private fun run() {
        val eventLoop = EventLoop(
            server,
            clock = { now },
            tryConsumeShutdownRequest = server::tryConsumeShutdownRequest,
        )
        eventLoop.run()
    }

    @BeforeTest
    fun emptyTheLog() {
        takeLogged()
    }

    // Every line logged since the test began.
    private fun logged(): List<String> = logLines.also { it += takeLogged() }

    @Test
    fun `a client whose login is done joins the chat in that round`() {
        val alice = FakeClientConnection("alice")
        server.rounds += { server.events += SshEvent.LoggedIn(alice) }
        server.rounds += { assertTrue("Welcome" in alice.takeSentText(), "welcomed in the first round") }
        run()
    }

    @Test
    fun `a client with a name the chat refuses is told why and dropped`() {
        val hostile = FakeClientConnection("ali\u0007ce", clientAddress = "203.0.113.9:50001")
        val alice = FakeClientConnection("alice")
        val bob = FakeClientConnection("bob", clientAddress = "203.0.113.8:50001")
        server.rounds += { listOf(alice, hostile, bob).forEach { server.events += SshEvent.LoggedIn(it) } }
        server.rounds += { bob.takeSentText(); server.events += hostile.sends("hello\r") }
        server.rounds += { assertFalse("hello" in bob.takeSentText(), "never a visit") }
        run()
        assertTrue(hostile.takeSentText().contains(NICK_NOT_ALLOWED_NOTICE))
        assertEquals(1, hostile.closeStatus)
        assertTrue(hostile.isClosed)
        val refusal = "INFO 203.0.113.9:50001 SHA256:alice - join refused, username 'ali\\x07ce': nick not allowed"
        assertTrue(refusal in logged(), "$logLines")
    }

    @Test
    fun `what a client sends is served in the round it arrives`() {
        val alice = FakeClientConnection("alice")
        val bob = FakeClientConnection("bob", clientAddress = "203.0.113.8:50001")
        server.rounds += { server.events += SshEvent.LoggedIn(alice); server.events += SshEvent.LoggedIn(bob) }
        server.rounds += { bob.takeSentText(); server.events += alice.sends("hello\r") }
        server.rounds += { assertTrue("hello" in bob.takeSentText(), "bob sees it in the same round") }
        run()
    }

    @Test
    fun `a client whose output overflowed is closed in that round`() {
        val alice = FakeClientConnection("alice")
        val bob = FakeClientConnection("bob", clientAddress = "203.0.113.8:50001")
        server.rounds += { server.events += SshEvent.LoggedIn(alice); server.events += SshEvent.LoggedIn(bob) }
        server.rounds += { server.events += SshEvent.Overflowed(bob, Buffer.OUTPUT); server.events += alice.sends("hello\r") }
        server.rounds += { assertTrue(bob.isClosed, "bob stays open until something else happens to him") }
        run()
        assertTrue("INFO 203.0.113.8:50001 SHA256:bob 'bob' leave dropped, not reading" in logged(), "$logLines")
    }

    @Test
    fun `a shutdown tells the chatting users and closes every connection`() {
        val alice = FakeClientConnection("alice")
        server.rounds += { server.events += SshEvent.LoggedIn(alice) }
        server.rounds += { alice.takeSentText() }
        run()
        assertTrue(alice.takeSentText().contains("server shutting down"))
        assertTrue(alice.isClosed)
    }

    @Test
    fun `a client that logged in as the shutdown came is told of it and closed`() {
        val alice = FakeClientConnection("alice")
        server.events += SshEvent.LoggedIn(alice)
        run()
        assertTrue(alice.takeSentText().contains("server shutting down"))
        assertTrue(alice.isClosed)
    }

    @Test
    fun `a shutdown logs that the reactor stopped after the leaves`() {
        server.rounds += { server.events += SshEvent.LoggedIn(FakeClientConnection("alice")) }
        run()
        assertEquals("INFO - - - stop reactor stopped", logged().last())
    }

    @Test
    fun `with nothing to do the reactor waits without a limit`() {
        server.rounds += {}
        run()
        assertEquals(WAIT_WITHOUT_LIMIT, server.timeouts.first())
    }

    @Test
    fun `the reactor ends no visit without an event`() {
        val alice = FakeClientConnection("alice")
        val bob = FakeClientConnection("bob", clientAddress = "203.0.113.8:50001")
        server.rounds += { server.events += SshEvent.LoggedIn(alice); server.events += SshEvent.LoggedIn(bob) }
        server.rounds += { bob.takeSentText(); now += TIME_FOR_A_CHECK }
        server.rounds += {}
        server.rounds += { assertFalse("left" in bob.takeSentText(), "found alice with no check or signal") }
        run()
    }

    @Test
    fun `a person whose connection was lost leaves at once`() {
        val alice = FakeClientConnection("alice")
        val bob = FakeClientConnection("bob", clientAddress = "203.0.113.8:50001")
        server.rounds += { server.events += SshEvent.LoggedIn(alice); server.events += SshEvent.LoggedIn(bob) }
        server.rounds += { bob.takeSentText(); server.events += alice.ends() }
        server.rounds += { assertTrue("left" in bob.takeSentText(), "still there after the connection was lost") }
        run()
    }
}
