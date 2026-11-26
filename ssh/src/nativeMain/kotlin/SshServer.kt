package io.github.dandidev.sshc.ssh

import io.github.dandidev.sshc.ssh.internal.LibSshServer
import kotlin.time.Duration

/** What [SshServer.awaitEvents] takes to wait as long as nothing happens. */
public const val WAIT_WITHOUT_LIMIT: Int = -1

/**
 * The SSH server as the program sees it: logged-in clients and the one place to wait. libssh and the logins
 * stay behind it.
 */
public interface SshServer {
    /**
     * Sends the clients' queued output, waits for activity for at most [timeoutMs], 0 not at all,
     * [WAIT_WITHOUT_LIMIT] without a limit, advances the logins, and returns what happened. It waits less when a time
     * of its own runs out sooner, a login's limit or a graceful close's grace, and not at all when something is
     * already waiting to be reported or a login has more to do at once.
     */
    public fun awaitEvents(timeoutMs: Int): List<SshEvent>

    /** Makes [awaitEvents] also wake when [fd] is readable, as for the shutdown pipe. */
    public fun alsoWakeOn(fd: Int)

    /** Closes the logins in progress and stops listening; every client must have been closed before. */
    public fun stop()
}

/**
 * Starts the server, or returns null if it can't run; [maxConnections] counts logins in progress too. The server
 * reads the time from [clock], monotonic, to know when a login's limit or a graceful close's grace runs out.
 */
public fun startSshServer(
    port: String,
    hostkey: String,
    maxConnections: Int,
    clock: () -> Duration,
): SshServer? {
    val server = LibSshServer(port, hostkey, maxConnections, clock)
    if (server.tryStartListening()) return server
    server.stop()
    return null
}
