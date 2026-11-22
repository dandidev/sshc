@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_AGAIN
import libssh.SSH_ERROR
import libssh.ssh_handle_key_exchange
import libssh.ssh_is_connected
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** What `ssh_handle_key_exchange` returns on a non-blocking session, measured with libssh 0.12.2: the login takes the three results for "go on", "ready" and "drop". */
class SshHandleKeyExchangeTest {
    @Test
    fun `returns SSH_AGAIN while the client has not answered`() = withTcpClient { server, _ ->
        val session = server.acceptProbe()
        try {
            assertEquals(SSH_AGAIN, ssh_handle_key_exchange(session))
        } finally {
            server.freeSession(session)
        }
    }

    @Test
    fun `returns SSH_OK for an SSH client and leaves the session connected`() {
        val server = LoopbackServer()
        val client = RawClient(server.port)
        try {
            val session = server.keyExchanged(client)
            assertTrue(ssh_is_connected(session) != 0)
            server.freeSession(session)
        } finally {
            client.close()
            server.close()
        }
    }

    @Test
    fun `returns SSH_ERROR for a client that does not speak SSH`() = withTcpClient { server, client ->
        val session = server.acceptProbe()
        try {
            TcpProbe.send(client, "this is not an SSH client\r\n")
            assertEquals(SSH_ERROR, untilDecided(session))
        } finally {
            server.freeSession(session)
        }
    }

    @Test
    fun `returns SSH_ERROR for a client that closes before it has answered`() = withTcpClient { server, client ->
        val session = server.acceptProbe()
        try {
            assertEquals(SSH_AGAIN, ssh_handle_key_exchange(session))
            TcpProbe.close(client)
            assertEquals(SSH_ERROR, untilDecided(session))
        } finally {
            server.freeSession(session)
        }
    }

    private fun untilDecided(session: libssh.ssh_session): Int {
        val start = TimeSource.Monotonic.markNow()
        var result = SSH_AGAIN
        while (result == SSH_AGAIN && start.elapsedNow() < 5.seconds) result = ssh_handle_key_exchange(session)
        return result
    }

    private inline fun withTcpClient(test: (LoopbackServer, Int) -> Unit) {
        val server = LoopbackServer()
        val client = TcpProbe.startConnecting(server.port)
        try {
            test(server, client)
        } finally {
            TcpProbe.close(client)
            server.close()
        }
    }
}
