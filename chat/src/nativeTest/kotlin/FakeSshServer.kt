package io.github.dandidev.sshc.chat

import io.github.dandidev.sshc.ssh.SshServer
import io.github.dandidev.sshc.ssh.SshSession

/**
 * An SSH server without libssh: a test lines up the clients and what happens in each round, and reads how
 * long the reactor waited. Once the rounds run out, the reactor is told to shut down.
 */
internal class FakeSshServer : SshServer {
    /** Clients waiting to connect, oldest first. */
    val waitingClients = ArrayDeque<SshSession>()

    /** What happens while the reactor waits, one per round, oldest first. */
    val rounds = ArrayDeque<() -> Unit>()

    /** The timeout of every wait, in order. */
    val timeouts = mutableListOf<Int>()

    private var isShutdownRequested = false

    /** What the reactor gets as its shutdown request. */
    fun tryConsumeShutdownRequest(): Boolean = isShutdownRequested.also { isShutdownRequested = false }

    override fun waitForActivity(timeoutMs: Int) {
        timeouts += timeoutMs
        val round = rounds.removeFirstOrNull()
        if (round == null) isShutdownRequested = true else round()
    }

    override fun acceptOrNull(): SshSession? = waitingClients.removeFirstOrNull()

    override fun wakeWhenReadable(fd: Int) {}

    override fun close() {}
}
