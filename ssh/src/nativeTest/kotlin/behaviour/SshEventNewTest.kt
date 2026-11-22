@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.ssh.behaviour

import kotlinx.cinterop.ExperimentalForeignApi
import libssh.ssh_event_free
import libssh.ssh_event_new
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/** What `ssh_event_new` gives, measured with libssh 0.12.2: the one event the reactor waits in. */
class SshEventNewTest {
    @Test
    fun `returns an event`() {
        val event = ssh_event_new()
        assertNotNull(event)
        ssh_event_free(event)
    }

    @Test
    fun `returns a separate event on each call`() {
        val first = ssh_event_new()
        val second = ssh_event_new()
        try {
            assertNotEquals(first, second)
        } finally {
            ssh_event_free(first)
            ssh_event_free(second)
        }
    }
}
