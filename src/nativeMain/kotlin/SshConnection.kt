package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Connection
import io.github.dandidev.sshc.chat.LeaveReason
import io.github.dandidev.sshc.chat.Received
import io.github.dandidev.sshc.ssh.ClientOverflow
import io.github.dandidev.sshc.ssh.SshClient

/**
 * A user's connection over SSH: the chat's [Connection], carried by a client of the `ssh` module.
 *
 * It exists because the two modules don't know each other: the chat says what a user needs from a
 * connection, `ssh` offers a logged-in client, and this is the one place they meet. It only translates.
 * Reactor thread only.
 */
internal class SshConnection(private val client: SshClient) : Connection {
    override fun takeReceived(): Received = client.takeInput().let { Received(it.bytes, hasInputEnded = it.hasEnded) }

    override fun enqueue(bytes: ByteArray) = client.enqueue(bytes)

    override fun send() = client.send()

    override val overflow: LeaveReason?
        get() = when (client.overflow) {
            ClientOverflow.INPUT -> LeaveReason.INPUT_OVERFLOW
            ClientOverflow.OUTPUT -> LeaveReason.NOT_READING
            null -> null
        }

    override val hasEnded: Boolean get() = client.hasEnded

    override fun quit(exitStatus: Int) = client.quit(exitStatus)

    override fun close(exitStatus: Int?) = client.close(exitStatus)
}
