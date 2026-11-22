@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.SSH_OK
import libssh.ssh_bind_options_e
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What `ssh_bind_options_set` does with the three string options the listener sets, measured with libssh 0.12.2. */
class SshBindOptionsSetTest {
    @Test
    fun `takes the port as a string`() = withBareBind { bare ->
        assertEquals(SSH_OK, bare.set(ssh_bind_options_e.SSH_BIND_OPTIONS_BINDPORT_STR, bare.port.toString()))
    }

    @Test
    fun `takes the path of a host key file`() = withBareBind { bare ->
        assertEquals(SSH_OK, bare.set(ssh_bind_options_e.SSH_BIND_OPTIONS_HOSTKEY, bare.hostKeyPath))
    }

    @Test
    fun `takes the address`() = withBareBind { bare ->
        assertEquals(SSH_OK, bare.set(ssh_bind_options_e.SSH_BIND_OPTIONS_BINDADDR, "127.0.0.1"))
    }

    @Test
    fun `makes the bind listen on the port that was set`() = withBareBind { bare ->
        bare.setAllOptions()
        assertEquals(SSH_OK, libssh.ssh_bind_listen(bare.bind))
        assertTrue(TcpProbe.isEstablished(TcpProbe.startConnecting(bare.port).also { /* closed with the bind */ }))
    }
}
