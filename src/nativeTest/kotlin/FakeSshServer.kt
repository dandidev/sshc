package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.ClientConnection
import io.github.dandidev.sshc.ssh.SshServer

/**
 * An SSH server without libssh: a test lines up the clients that finish their login and what happens in
 * each round, and reads how long the reactor waited. Once the rounds run out, the reactor is told to shut down.
 */
internal class FakeSshServer : SshServer {
    /** Clients whose login is done, handed over at the next [processLogins]. */
    val loggedIn = ArrayDeque<ClientConnection>()

    /** What happens while the reactor waits, one per round, oldest first. */
    val rounds = ArrayDeque<() -> Unit>()

    /** The timeout of every wait, in order. */
    val timeouts = mutableListOf<Int>()

    override var hasPendingLoginWork = false

    private var isShutdownRequested = false

    /** What the reactor gets as its shutdown request. */
    fun tryConsumeShutdownRequest(): Boolean = isShutdownRequested.also { isShutdownRequested = false }

    override fun waitForEvents(timeoutMs: Int) {
        timeouts += timeoutMs
        val round = rounds.removeFirstOrNull()
        if (round == null) isShutdownRequested = true else round()
    }

    override fun processLogins(): List<ClientConnection> = loggedIn.toList().also { loggedIn.clear() }

    override fun alsoWakeOn(fd: Int) {}

    override fun stop() {}
}
