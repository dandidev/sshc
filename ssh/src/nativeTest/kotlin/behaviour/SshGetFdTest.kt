@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.ssh_free
import libssh.ssh_get_fd
import libssh.ssh_new
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val NO_SOCKET = -1

/** What `ssh_get_fd` gives, measured with libssh 0.12.2: the connection's socket, which the shared event watches and the program makes non-blocking. */
class SshGetFdTest {
    @Test
    fun `is -1 for a session that is not connected`() {
        val session = ssh_new()
        try {
            assertEquals(NO_SOCKET, ssh_get_fd(session))
        } finally {
            ssh_free(session)
        }
    }

    @Test
    fun `is the socket of the connection for an accepted session`() {
        val server = LoopbackServer()
        val client = TcpProbe.startConnecting(server.port)
        try {
            val session = server.acceptProbe()
            val fd = ssh_get_fd(session)
            assertTrue(fd >= 0)
            assertFalse(TcpProbe.hasBytes(fd), "bytes to read before the client sent any")
            TcpProbe.send(client, "hello")
            assertTrue(TcpProbe.hasBytes(fd, waitMs = 1000))
            server.freeSession(session)
        } finally {
            TcpProbe.close(client)
            server.close()
        }
    }
}
