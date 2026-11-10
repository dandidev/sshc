package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.LeaveReason
import io.github.dandidev.sshc.ssh.ClientOverflow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** How an SSH client becomes a user's connection: what the chat gets, and what reaches the client. */
class SshConnectionTest {
    private val client = FakeSshClient()
    private val connection = SshConnection(client)

    @Test
    fun `what the client sent comes in with the end of its input`() {
        client.clientSends("hello\r")
        client.clientEndsInput()
        val received = connection.takeReceived()
        assertEquals("hello\r", received.bytes.single().decodeToString())
        assertTrue(received.hasInputEnded)
    }

    @Test
    fun `a full store is the reason to leave`() {
        assertNull(connection.overflow)
        client.overflow = ClientOverflow.INPUT
        assertEquals(LeaveReason.INPUT_OVERFLOW, connection.overflow)
        client.overflow = ClientOverflow.OUTPUT
        assertEquals(LeaveReason.NOT_READING, connection.overflow)
    }

    @Test
    fun `output and a quit and a close reach the client`() {
        connection.enqueue("hi".encodeToByteArray())
        connection.send()
        assertEquals("hi", client.takeSentText())
        connection.quit(0)
        assertEquals(0, client.quitStatus)
        connection.close(1)
        assertEquals(1, client.closeStatus)
        assertTrue(client.isClosed)
    }

    @Test
    fun `the end of the connection is the client's`() {
        client.hasEnded = true
        assertTrue(connection.hasEnded)
    }
}
