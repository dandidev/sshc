package io.github.dandidev.sshc.ssh

import io.github.dandidev.sshc.ssh.internal.LibSshServer
import kotlin.time.Duration

/**
 * The SSH server as the program sees it: logged-in clients and the one place to wait. libssh and the logins
 * stay behind it.
 */
public interface SshServer {
    /**
     * Waits for activity for at most [timeoutMs], 0 not at all, -1 without a limit; chatting clients' callbacks run
     * meanwhile. A client whose connection ended, which libssh reports only as a failed poll, is signalled through
     * its [SshClient.listen] callback before this returns.
     */
    public fun waitForActivity(timeoutMs: Int)

    /**
     * The earliest time something in the server runs out without any signal, a login's time limit or a quit's
     * grace, or null if nothing will; [waitForActivity] should not wait past it.
     */
    public val nextDeadline: Duration?

    /** Advances the logins and returns the clients whose login is done, each the program's from then on. */
    public fun advanceLogins(): List<SshClient>

    /** Whether a login has more to do at once, so the next [waitForActivity] shouldn't wait. */
    public val hasMoreLoginWork: Boolean

    /** Makes [waitForActivity] also wake when [fd] is readable, as for the shutdown pipe. */
    public fun wakeWhenReadable(fd: Int)

    /** Closes the logins in progress and stops listening; every client must have been closed before. */
    public fun close()
}

/** Starts the server, or returns null if it can't run; [maxConnections] counts logins in progress too. */
public fun openSshServer(
    port: String,
    hostkey: String,
    maxConnections: Int,
    clock: () -> Duration,
    events: SshServerEvents,
): SshServer? {
    val server = LibSshServer(port, hostkey, maxConnections, clock, events)
    if (server.tryListen()) return server
    server.close()
    return null
}
