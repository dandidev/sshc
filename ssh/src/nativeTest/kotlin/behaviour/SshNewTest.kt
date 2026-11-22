@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.ssh_free
import libssh.ssh_new
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/** What `ssh_new` gives, measured with libssh 0.12.2: the empty session the listener has `ssh_bind_accept` fill. */
class SshNewTest {
    @Test
    fun `returns a session`() {
        val session = ssh_new()
        assertNotNull(session)
        ssh_free(session)
    }

    @Test
    fun `returns a separate session on each call`() {
        val first = ssh_new()
        val second = ssh_new()
        try {
            assertNotEquals(first, second)
        } finally {
            ssh_free(first)
            ssh_free(second)
        }
    }
}
