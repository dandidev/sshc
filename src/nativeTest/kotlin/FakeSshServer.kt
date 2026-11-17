package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.SshClient
import io.github.dandidev.sshc.ssh.SshServer
import kotlin.time.Duration

/**
 * An SSH server without libssh: a test lines up the clients that finish their login and what happens in
 * each round, and reads how long the reactor waited. Once the rounds run out, the reactor is told to shut down.
 */
internal class FakeSshServer : SshServer {
    /** Clients whose login is done, handed over at the next [advanceLogins]. */
    val loggedIn = ArrayDeque<SshClient>()

    /** What happens while the reactor waits, one per round, oldest first. */
    val rounds = ArrayDeque<() -> Unit>()

    /** The timeout of every wait, in order. */
    val timeouts = mutableListOf<Int>()

    override var hasMoreLoginWork = false

    /** The time something in the fake server runs out, or null. */
    override var nextDeadline: Duration? = null

    private var isShutdownRequested = false

    /** What the reactor gets as its shutdown request. */
    fun tryConsumeShutdownRequest(): Boolean = isShutdownRequested.also { isShutdownRequested = false }

    override fun waitForActivity(timeoutMs: Int) {
        timeouts += timeoutMs
        val round = rounds.removeFirstOrNull()
        if (round == null) isShutdownRequested = true else round()
    }

    override fun advanceLogins(): List<SshClient> = loggedIn.toList().also { loggedIn.clear() }

    override fun wakeWhenReadable(fd: Int) {}

    override fun close() {}
}
