package io.github.dandidev.sshc.ssh

import io.github.dandidev.sshc.ssh.internal.LibSshServer
import kotlin.time.Duration

/** What [SshServer.waitForEvents] takes to wait as long as nothing happens. */
public const val WAIT_WITHOUT_LIMIT: Int = -1

/**
 * The SSH server as the program sees it: logged-in clients and the one place to wait. libssh and the logins
 * stay behind it.
 */
public interface SshServer {
    /**
     * Waits for activity for at most [timeoutMs], 0 not at all, [WAIT_WITHOUT_LIMIT] without a limit; chatting
     * clients' callbacks run meanwhile. It waits less when a time of its own runs out sooner, a login's limit or a
     * graceful close's grace, and not at all when a login has more to do at once.
     */
    public fun waitForEvents(timeoutMs: Int)

    /**
     * Advances the logins and returns the clients whose login is done, each the program's from then on. It also
     * signals, through [ClientConnection.notifyOnActivity], each client whose connection has ended or whose graceful close has run out of
     * time, as libssh reports a connection that failed while polling only as a failed poll.
     */
    public fun processLogins(): List<ClientConnection>

    /** Makes [waitForEvents] also wake when [fd] is readable, as for the shutdown pipe. */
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
