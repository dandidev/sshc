package io.github.dandidev.sshc

import io.github.dandidev.sshc.ssh.SshEvent
import io.github.dandidev.sshc.ssh.SshServer

/**
 * An SSH server without libssh: a test lines up what happens in each round as events, and reads how long the reactor
 * was let wait. Once the rounds run out, the reactor is told to shut down.
 */
internal class FakeSshServer : SshServer {
    /** What happens while the reactor waits, one per round, oldest first; each adds to [events]. */
    val rounds = ArrayDeque<() -> Unit>()

    /** The events the current round reports, in order. */
    val events = mutableListOf<SshEvent>()

    /** The timeout of every wait, in order. */
    val timeouts = mutableListOf<Int>()

    private var isShutdownRequested = false

    /** What the reactor gets as its shutdown request. */
    fun tryConsumeShutdownRequest(): Boolean = isShutdownRequested.also { isShutdownRequested = false }

    override fun awaitEvents(timeoutMs: Int): List<SshEvent> {
        timeouts += timeoutMs
        val round = rounds.removeFirstOrNull()
        if (round == null) isShutdownRequested = true else round()
        return events.toList().also { events.clear() }
    }

    override fun alsoWakeOn(fd: Int) {}

    override fun stop() {}
}
