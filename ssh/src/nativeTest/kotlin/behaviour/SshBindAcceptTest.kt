@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import libssh.SSH_OK
import libssh.ssh_bind_accept
import libssh.ssh_bind_get_fd
import libssh.ssh_bind_listen
import libssh.ssh_free
import libssh.ssh_get_error
import libssh.ssh_get_fd
import libssh.ssh_new
import platform.posix.F_SETFL
import platform.posix.O_NONBLOCK
import platform.posix.fcntl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** What `ssh_bind_accept` does, measured with libssh 0.12.2: the listener makes the accepted socket non-blocking itself, and accepts only after a poll. */
class SshBindAcceptTest {
    @Test
    fun `returns SSH_OK and a session with a socket for a waiting connection`() = listeningBind { bare ->
        val client = TcpProbe.startConnecting(bare.port)
        val session = ssh_new()
        try {
            assertEquals(SSH_OK, ssh_bind_accept(bare.bind, session))
            assertTrue(ssh_get_fd(session) >= 0)
        } finally {
            ssh_free(session)
            TcpProbe.close(client)
        }
    }

    @Test
    fun `leaves the accepted socket blocking`() = listeningBind { bare ->
        val client = TcpProbe.startConnecting(bare.port)
        val session = ssh_new()
        try {
            ssh_bind_accept(bare.bind, session)
            assertFalse(TcpProbe.isNonBlocking(ssh_get_fd(session)))
        } finally {
            ssh_free(session)
            TcpProbe.close(client)
        }
    }

    @Test
    fun `returns an error with a reason and does not wait when no connection waits on a non-blocking socket`() = listeningBind { bare ->
        fcntl(ssh_bind_get_fd(bare.bind), F_SETFL, O_NONBLOCK)
        val session = ssh_new()
        try {
            assertNotEquals(SSH_OK, ssh_bind_accept(bare.bind, session))
            assertTrue(ssh_get_error(bare.bind)?.toKString().orEmpty().isNotBlank())
        } finally {
            ssh_free(session)
        }
    }

    private inline fun listeningBind(test: (BareBind) -> Unit) = withBareBind { bare ->
        bare.setAllOptions()
        assertEquals(SSH_OK, ssh_bind_listen(bare.bind))
        test(bare)
    }
}
