@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_AGAIN
import libssh.ssh_get_fd
import libssh.ssh_handle_key_exchange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** What `ssh_set_blocking` does to an accepted session, measured with libssh 0.12.2: libssh's calls return at once, and the socket's own mode stays. */
class SshSetBlockingTest {
    @Test
    fun `makes the key exchange return SSH_AGAIN at once for a client that says nothing`() = withSilentClient { server, _ ->
        val session = server.acceptProbe()
        try {
            val start = TimeSource.Monotonic.markNow()
            assertEquals(SSH_AGAIN, ssh_handle_key_exchange(session))
            assertTrue(start.elapsedNow() < 500.milliseconds, "it waited ${start.elapsedNow()}")
        } finally {
            server.freeSession(session)
        }
    }

    @Test
    fun `leaves the mode of the socket itself blocking`() = withSilentClient { server, _ ->
        val session = server.acceptProbe()
        try {
            assertFalse(TcpProbe.isNonBlocking(ssh_get_fd(session)))
        } finally {
            server.freeSession(session)
        }
    }

    private inline fun withSilentClient(test: (LoopbackServer, Int) -> Unit) {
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
