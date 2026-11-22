@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.ssh_bind_free
import libssh.ssh_bind_new
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/** What `ssh_bind_new` gives, measured with libssh 0.12.2: the handle the listener owns for its whole life. */
class SshBindNewTest {
    @Test
    fun `returns a bind`() {
        val bind = ssh_bind_new()
        assertNotNull(bind)
        ssh_bind_free(bind)
    }

    @Test
    fun `returns a separate bind on each call`() {
        val first = ssh_bind_new()
        val second = ssh_bind_new()
        try {
            assertNotEquals(first, second)
        } finally {
            ssh_bind_free(first)
            ssh_bind_free(second)
        }
    }
}
