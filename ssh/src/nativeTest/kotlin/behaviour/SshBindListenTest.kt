@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import libssh.SSH_OK
import libssh.ssh_bind_get_fd
import libssh.ssh_bind_listen
import libssh.ssh_bind_options_e
import libssh.ssh_get_error
import platform.posix.listen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val CONNECTIONS = 40
private const val LARGE_BACKLOG = 512

/**
 * What `ssh_bind_listen` does, measured with libssh 0.12.2: the program takes a failure as "the server can't run" and
 * prints libssh's reason, and raises the queue of waiting connections itself because libssh asks for a short one.
 */
class SshBindListenTest {
    @Test
    fun `returns SSH_OK and accepts connections once the options are set`() = withBareBind { bare ->
        bare.setAllOptions()
        assertEquals(SSH_OK, ssh_bind_listen(bare.bind))
        val client = TcpProbe.startConnecting(bare.port)
        try {
            assertTrue(TcpProbe.isEstablished(client))
        } finally {
            TcpProbe.close(client)
        }
    }

    @Test
    fun `fails with a reason when no host key was set`() = withBareBind { bare ->
        bare.set(ssh_bind_options_e.SSH_BIND_OPTIONS_BINDADDR, "127.0.0.1")
        bare.set(ssh_bind_options_e.SSH_BIND_OPTIONS_BINDPORT_STR, bare.port.toString())
        assertNotEquals(SSH_OK, ssh_bind_listen(bare.bind))
        assertTrue(ssh_get_error(bare.bind)?.toKString().orEmpty().isNotBlank())
    }

    @Test
    fun `fails with a reason when the host key file does not exist`() = withBareBind { bare ->
        bare.set(ssh_bind_options_e.SSH_BIND_OPTIONS_BINDADDR, "127.0.0.1")
        bare.set(ssh_bind_options_e.SSH_BIND_OPTIONS_BINDPORT_STR, bare.port.toString())
        bare.set(ssh_bind_options_e.SSH_BIND_OPTIONS_HOSTKEY, bare.hostKeyPath + ".missing")
        assertNotEquals(SSH_OK, ssh_bind_listen(bare.bind))
        assertTrue(ssh_get_error(bare.bind)?.toKString().orEmpty().isNotBlank())
    }

    @Test
    fun `fails with a reason when another bind already listens on the port`() = withBareBind { first ->
        withBareBind { second ->
            first.setAllOptions()
            assertEquals(SSH_OK, ssh_bind_listen(first.bind))
            second.set(ssh_bind_options_e.SSH_BIND_OPTIONS_BINDADDR, "127.0.0.1")
            second.set(ssh_bind_options_e.SSH_BIND_OPTIONS_BINDPORT_STR, first.port.toString())
            second.set(ssh_bind_options_e.SSH_BIND_OPTIONS_HOSTKEY, second.hostKeyPath)
            assertNotEquals(SSH_OK, ssh_bind_listen(second.bind))
            assertTrue(ssh_get_error(second.bind)?.toKString().orEmpty().isNotBlank())
        }
    }

    @Test
    fun `leaves room for only a few waiting connections until the program raises the queue`() = withBareBind { bare ->
        bare.setAllOptions()
        ssh_bind_listen(bare.bind)
        val established = countEstablished(bare.port)
        assertTrue(established < CONNECTIONS, "all $CONNECTIONS were queued, so libssh's queue is not short")
    }

    @Test
    fun `lets a later listen call on its socket raise the queue of waiting connections`() = withBareBind { bare ->
        bare.setAllOptions()
        ssh_bind_listen(bare.bind)
        listen(ssh_bind_get_fd(bare.bind), LARGE_BACKLOG)
        assertEquals(CONNECTIONS, countEstablished(bare.port))
    }

    private fun countEstablished(port: Int): Int {
        val clients = List(CONNECTIONS) { TcpProbe.startConnecting(port) }
        try {
            return clients.count(TcpProbe::isEstablished)
        } finally {
            clients.forEach(TcpProbe::close)
        }
    }
}
