package io.github.dandidev.sshc

import io.github.dandidev.sshc.FakeSshSession.Answer
import io.github.dandidev.sshc.chat.Chat
import io.github.dandidev.sshc.ssh.KeyExchangeStatus
import io.github.dandidev.sshc.ssh.SshRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration

/** The event loop round by round, against a fake server: no libssh, no sockets, no timing. */
class ReactorTest {
    private val server = FakeSshServer()

    private fun run(admission: Admission = Admission()) {
        val reactor = Reactor(
            Chat(), admission, server, LogQueue(output = {}),
            clock = { Duration.ZERO },
            tryConsumeShutdownRequest = server::tryConsumeShutdownRequest,
        )
        reactor.run()
    }

    // A client that logs in and chats once its key exchange is done, which takes more than the first try.
    private fun chattingClient(nick: String) = FakeSshSession().apply {
        keyExchange = KeyExchangeStatus.Pending
        requests += SshRequest.PublicKeyAuth.Signed(nick, "SHA256:$nick")
        requests += SshRequest.SessionChannel
        requests += SshRequest.Shell
    }

    @Test
    fun `a new client's login starts in the round it is accepted`() {
        val client = FakeSshSession().apply { requests += SshRequest.PublicKeyAuth.Probe }
        server.waitingClients += client
        server.rounds += {}
        run()
        assertEquals(listOf(Answer.SIGNATURE_ASKED), client.answers)
    }

    @Test
    fun `a client the admission refuses is closed at once`() {
        val client = FakeSshSession().apply { requests += SshRequest.PublicKeyAuth.Probe }
        server.waitingClients += client
        server.rounds += {}
        run(Admission(maxConnections = 0))
        assertTrue(client.isClosed)
        assertEquals(emptyList(), client.answers, "no login")
    }

    @Test
    fun `a login that fails closes its session`() {
        val client = FakeSshSession().apply { keyExchange = KeyExchangeStatus.Failed("no common algorithm") }
        server.waitingClients += client
        server.rounds += {}
        server.rounds += { assertTrue(client.isClosed, "closed before the shutdown") }
        run()
    }

    @Test
    fun `a shutdown tells the chatting users and closes every login and connection`() {
        val chatting = chattingClient("alice")
        val loggingIn = FakeSshSession().apply { requests += SshRequest.PublicKeyAuth.Probe }
        server.waitingClients += chatting
        server.rounds += {}
        server.rounds += {
            chatting.keyExchange = KeyExchangeStatus.Done
            server.waitingClients += loggingIn
        }
        server.rounds += {}
        run()
        assertTrue(chatting.channel!!.takeSentText().contains("server shutting down"))
        assertTrue(chatting.isClosed, "the connection")
        assertTrue(loggingIn.isClosed, "the login")
    }

    @Test
    fun `the reactor doesn't wait while a login has more to do`() {
        val client = FakeSshSession()
        repeat(2 * MAX_SSH_MESSAGES_PER_ROUND + 1) { client.requests += SshRequest.OtherAuth }
        server.waitingClients += client
        repeat(3) { server.rounds += {} }
        run()
        assertEquals(listOf(HOUSEKEEPING_INTERVAL_MS.toInt(), 0, HOUSEKEEPING_INTERVAL_MS.toInt()), server.timeouts.take(3))
    }
}
