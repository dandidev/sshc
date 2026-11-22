@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import libssh.SSH_OK
import libssh.ssh_bind_get_fd
import libssh.ssh_bind_listen
import platform.posix.POLLIN
import platform.posix.poll
import platform.posix.pollfd
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val NO_SOCKET = -1

/** What `ssh_bind_get_fd` gives, measured with libssh 0.12.2: the listening socket the reactor waits on and makes non-blocking. */
class SshBindGetFdTest {
    @Test
    fun `is -1 before the bind listens`() = withBareBind { bare ->
        assertEquals(NO_SOCKET, ssh_bind_get_fd(bare.bind))
    }

    @Test
    fun `is a socket after the bind listens`() = withBareBind { bare ->
        bare.setAllOptions()
        assertEquals(SSH_OK, ssh_bind_listen(bare.bind))
        assertTrue(ssh_bind_get_fd(bare.bind) >= 0)
    }

    @Test
    fun `becomes readable when a client connects`() = withBareBind { bare ->
        bare.setAllOptions()
        ssh_bind_listen(bare.bind)
        val fd = ssh_bind_get_fd(bare.bind)
        assertTrue(!isReadable(fd), "readable with nobody connecting")
        val client = TcpProbe.startConnecting(bare.port)
        try {
            assertTrue(isReadable(fd))
        } finally {
            TcpProbe.close(client)
        }
    }

    private fun isReadable(fd: Int): Boolean = memScoped {
        val waiting = alloc<pollfd>()
        waiting.fd = fd
        waiting.events = POLLIN.toShort()
        poll(waiting.ptr, 1u, 100) > 0
    }
}
