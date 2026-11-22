@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_OK
import libssh.ssh_bind_listen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What `ssh_bind_free` does, measured with libssh 0.12.2: it closes the listening socket, which the listener relies on when it closes. */
class SshBindFreeTest {
    @Test
    fun `closes the listening socket`() = withBareBind { bare ->
        bare.setAllOptions()
        assertEquals(SSH_OK, ssh_bind_listen(bare.bind))
        assertFalse(TcpProbe.isRefused(bare.port), "refused while listening")
        bare.free()
        assertTrue(TcpProbe.isRefused(bare.port))
    }

    @Test
    fun `frees a bind that never listened`() = withBareBind { bare ->
        bare.free()
    }

    @Test
    fun `lets another bind listen on the port at once`() = withBareBind { first ->
        withBareBind { second ->
            first.setAllOptions()
            ssh_bind_listen(first.bind)
            first.free()
            second.set(libssh.ssh_bind_options_e.SSH_BIND_OPTIONS_BINDADDR, "127.0.0.1")
            second.set(libssh.ssh_bind_options_e.SSH_BIND_OPTIONS_BINDPORT_STR, first.port.toString())
            second.set(libssh.ssh_bind_options_e.SSH_BIND_OPTIONS_HOSTKEY, second.hostKeyPath)
            assertEquals(SSH_OK, ssh_bind_listen(second.bind))
        }
    }
}
