@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import io.github.dandidev.sshc.ssh.internal.ChannelListener
import io.github.dandidev.sshc.ssh.internal.Poller
import io.github.dandidev.sshc.ssh.internal.KeyExchangeStatus
import io.github.dandidev.sshc.ssh.internal.LibSshSession
import io.github.dandidev.sshc.ssh.internal.SshRequest
import io.github.dandidev.sshc.ssh.internal.username
import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_AUTH_METHOD_PUBLICKEY
import libssh.SSH_ERROR
import platform.posix.usleep
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val RETRIES = 100
private const val PAUSE_MICROSECONDS = 1000u

// A bell, a byte that is no UTF-8 and a field separator, each of which a log must keep.
private val NOT_UTF8_USER = byteArrayOf('a'.code.toByte(), 0x07, 0xff.toByte(), ';'.code.toByte())

/**
 * What `LibSshSession` makes of libssh's results, measured against a real loopback connection with libssh 0.12.2: the
 * key exchange's three ends, each request as a plain value, what each answer lets the client do, and what a reset
 * leaves behind. Layer 2: the libssh calls themselves are pinned one by one in the `Ssh<Function>Test` classes.
 */
class LibSshSessionTest {
    @Test
    fun `reports a pending key exchange while the client has not answered`() = withSessionOfPlainClient { session, _ ->
        assertEquals(KeyExchangeStatus.Pending, session.continueKeyExchange())
    }

    @Test
    fun `reports a done key exchange for an SSH client and a connected session`() = withWrappedSession { wrapped ->
        assertEquals(KeyExchangeStatus.Done, wrapped.awaitKeyExchange())
        assertTrue(wrapped.session.isConnected)
    }

    @Test
    fun `reports a failed key exchange with libssh's explanation for a client that does not speak SSH`() = withSessionOfPlainClient { session, client ->
        TcpProbe.send(client, "this is not an SSH client\r\n")
        var status = session.continueKeyExchange()
        repeat(RETRIES) {
            if (status == KeyExchangeStatus.Pending) {
                usleep(PAUSE_MICROSECONDS)
                status = session.continueKeyExchange()
            }
        }
        assertTrue(assertIs<KeyExchangeStatus.Failed>(status).error.orEmpty().isNotBlank(), "no explanation")
    }

    @Test
    fun `has no error and the loopback address with the client's port for a session that is fine`() = withWrappedSession { wrapped ->
        wrapped.awaitKeyExchange()
        assertNull(wrapped.session.lastError)
        assertEquals("127.0.0.1:${wrapped.client.localPort}", wrapped.session.clientAddress)
    }

    @Test
    fun `offers a client that asks only public key authentication and sees its request as another kind with the user name`() = withWrappedSession { wrapped ->
        wrapped.awaitKeyExchange()
        wrapped.session.allowOnlyPublicKeyAuth()
        var offered: Int? = null
        var otherAuth: SshRequest.OtherAuthMethod? = null
        repeat(RETRIES) {
            if (offered == null) {
                wrapped.client.stepConnecting()
                when (val request = wrapped.session.nextRequestOrNull()) {
                    is SshRequest.OtherAuthMethod -> {
                        otherAuth = request
                        wrapped.session.rejectRequest()
                    }
                    null -> {}
                    else -> wrapped.session.rejectRequest()
                }
                offered = wrapped.client.offeredAuthMethodsOrNull()
                usleep(PAUSE_MICROSECONDS)
            }
        }
        assertEquals(SshRequest.OtherAuthMethod(username(RawClient.USER)), otherAuth)
        assertEquals(SSH_AUTH_METHOD_PUBLICKEY.toInt(), offered)
    }

    @Test
    fun `gives a password authentication as its own kind with the user name`() = withWrappedSession { wrapped ->
        wrapped.awaitKeyExchange()
        wrapped.session.allowOnlyPublicKeyAuth()
        var request: SshRequest? = null
        repeat(RETRIES) {
            if (request !is SshRequest.PasswordAuth) {
                if (wrapped.client.stepConnecting()) wrapped.client.tryPasswordOrNull()
                request = wrapped.session.nextRequestOrNull()
                if (request != null) wrapped.session.rejectRequest()
                usleep(PAUSE_MICROSECONDS)
            }
        }
        assertEquals(SshRequest.PasswordAuth(username(RawClient.USER)), request)
    }

    @Test
    fun `gives the signed public key with the user name and the fingerprint of the client's key`() = withWrappedSession { wrapped ->
        wrapped.awaitKeyExchange()
        wrapped.session.allowOnlyPublicKeyAuth()
        assertEquals(SshRequest.Other, wrapped.nextRequest())
        wrapped.session.rejectRequest()
        val signed = assertIs<SshRequest.PublicKeyAuth.SignedKey>(wrapped.nextRequest())
        assertEquals(RawClient.USER, signed.username.toString())
        assertEquals(fingerprintOf(wrapped.client.publicKey), signed.fingerprint)
    }

    @Test
    fun `gives the user name byte for byte when it is not UTF-8`() = withWrappedSession(user = NOT_UTF8_USER) { wrapped ->
        wrapped.awaitKeyExchange()
        wrapped.session.allowOnlyPublicKeyAuth()
        wrapped.nextRequest()
        wrapped.session.rejectRequest()
        val signed = assertIs<SshRequest.PublicKeyAuth.SignedKey>(wrapped.nextRequest())
        assertContentEquals(NOT_UTF8_USER, signed.username.toBytes())
    }

    @Test
    fun `gives a probe first for a client that asks about its key and the signed key after the answer`() = withWrappedSession(probesKeyFirst = true) { wrapped ->
        wrapped.awaitKeyExchange()
        wrapped.session.allowOnlyPublicKeyAuth()
        wrapped.nextRequest()
        wrapped.session.rejectRequest()
        assertEquals(SshRequest.PublicKeyAuth.KeyQuery(username(RawClient.USER)), wrapped.nextRequest())
        wrapped.session.requestSignature()
        assertIs<SshRequest.PublicKeyAuth.SignedKey>(wrapped.nextRequest())
    }

    @Test
    fun `leads the client through the channel and the shell to a finished login`() = withWrappedSession { wrapped ->
        wrapped.awaitKeyExchange()
        wrapped.session.allowOnlyPublicKeyAuth()
        wrapped.nextRequest()
        wrapped.session.rejectRequest()
        assertIs<SshRequest.PublicKeyAuth.SignedKey>(wrapped.nextRequest())
        wrapped.session.acceptAuthentication()
        assertEquals(SshRequest.SessionChannel, wrapped.nextRequest())
        assertNotNull(wrapped.session.acceptChannelOrNull())
        assertEquals(SshRequest.ShellRequest, wrapped.nextRequest())
        assertFalse(wrapped.client.isLoggedIn, "logged in before the shell was accepted")
        wrapped.session.acceptShell()
        wrapped.letClientAct()
        assertTrue(wrapped.client.isLoggedIn)
    }

    @Test
    fun `gives a request for a pty as another kind and refuse tells the client no`() = withWrappedSession { wrapped ->
        wrapped.logIn(discardFurtherRequests = false)
        wrapped.client.askForPtyOrNull()
        assertEquals(SshRequest.Other, awaitRequestAfterPoll(wrapped))
        wrapped.session.rejectRequest()
        var answer: Int? = null
        repeat(RETRIES) {
            if (answer == null) {
                wrapped.session.pollNow()
                answer = wrapped.client.askForPtyOrNull()
                usleep(PAUSE_MICROSECONDS)
            }
        }
        assertEquals(SSH_ERROR, answer)
    }

    @Test
    fun `gives a request to run a command as its own kind`() = withWrappedSession { wrapped ->
        wrapped.logIn(discardFurtherRequests = false)
        wrapped.client.askForExecOrNull()
        assertEquals(SshRequest.ExecRequest, awaitRequestAfterPoll(wrapped))
    }

    @Test
    fun `gives no request again while the one it gave is unanswered`() = withWrappedSession { wrapped ->
        wrapped.awaitKeyExchange()
        wrapped.session.allowOnlyPublicKeyAuth()
        assertEquals(SshRequest.Other, wrapped.nextRequest())
        wrapped.letClientAct()
        assertNull(wrapped.session.nextRequestOrNull())
    }

    @Test
    fun `discards a later request without a reply`() = withWrappedSession { wrapped ->
        wrapped.logIn()
        wrapped.client.askForPtyOrNull()
        repeat(RETRIES) {
            wrapped.session.pollNow()
            assertNull(wrapped.session.nextRequestOrNull())
            assertNull(wrapped.client.askForPtyOrNull(), "the client got an answer")
            usleep(PAUSE_MICROSECONDS)
        }
    }

    @Test
    fun `leaves a session that has not joined the poller alone when its peer resets`() = withWrappedSession { wrapped ->
        wrapped.awaitKeyExchange()
        wrapped.client.reset()
        repeat(RETRIES) {
            wrapped.session.pollNow()
            usleep(PAUSE_MICROSECONDS)
        }
        assertTrue(wrapped.session.isConnected)
    }

    @Test
    fun `finds a session that has joined the poller ended with the socket error when its peer resets`() = withWrappedSession { wrapped ->
        wrapped.logIn()
        wrapped.client.reset()
        wrapped.session.pollNow()
        assertFalse(wrapped.session.isConnected)
        assertEquals("Socket error: Connection reset by peer", wrapped.session.lastError)
    }

    @Test
    fun `ends the connection when it closes so that the client sees the end`() = withWrappedSession { wrapped ->
        wrapped.logIn()
        assertFalse(wrapped.client.hasServerEnded(waitMs = 100), "ended before the close")
        wrapped.closeSession()
        assertTrue(wrapped.client.hasServerEnded())
    }

    @Test
    fun `closes a session whose peer has reset`() = withWrappedSession { wrapped ->
        wrapped.logIn()
        wrapped.client.reset()
        wrapped.session.pollNow()
        wrapped.closeSession()
    }

    @Test
    fun `starts reading so that the shared wait passes what the client sends to the listener`() = withWrappedSession { wrapped ->
        wrapped.logIn(joinsPoller = false)
        val stored = StringBuilder()
        wrapped.session.startReading(object : ChannelListener {
            override fun onData(bytes: ByteArray) {
                stored.append(bytes.decodeToString())
            }
            override fun onEof() {}
            override fun onChannelClose() {}
            override fun onWindowOpen() {}
        })
        wrapped.client.send("hello\n")
        repeat(RETRIES) {
            if (stored.isEmpty()) {
                wrapped.poller.waitForEvents(0)
                usleep(PAUSE_MICROSECONDS)
            }
        }
        assertEquals("hello\n", stored.toString())
    }

    private fun awaitRequestAfterPoll(wrapped: WrappedSession): SshRequest {
        repeat(RETRIES) {
            wrapped.session.pollNow()
            wrapped.session.nextRequestOrNull()?.let { return it }
            usleep(PAUSE_MICROSECONDS)
        }
        error("no request came")
    }

    private inline fun withSessionOfPlainClient(test: (LibSshSession, Int) -> Unit) {
        val server = LoopbackServer()
        val client = TcpProbe.startConnecting(server.port)
        val poller = Poller()
        val session = LibSshSession(checkNotNull(server.acceptSessionOrNull()), poller)
        try {
            test(session, client)
        } finally {
            session.close()
            poller.close()
            TcpProbe.close(client)
            server.close()
        }
    }
}
