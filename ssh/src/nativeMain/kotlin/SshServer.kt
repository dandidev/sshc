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
     * meanwhile.
     */
    public fun waitForEvents(timeoutMs: Int)

    /**
     * Advances the logins and returns the clients whose login is done, each the program's from then on. It also
     * signals, through [ClientConnection.notifyOnActivity], each client whose connection has ended or whose graceful close has run out of
     * time, as libssh reports a connection that failed while polling only as a failed poll.
     */
    public fun processLogins(): List<ClientConnection>

    /** Whether a login has more to do at once, so the next [waitForEvents] shouldn't wait. */
    public val hasPendingLoginWork: Boolean

    /** Makes [waitForEvents] also wake when [fd] is readable, as for the shutdown pipe. */
    public fun alsoWakeOn(fd: Int)

    /** Closes the logins in progress and stops listening; every client must have been closed before. */
    public fun stop()
}

/**
 * Starts the server, or returns null if it can't run; [maxConnections] counts logins in progress too. The server
 * calls [wakeAt] with each time that runs out without a signal, a login's limit or a graceful close's grace, so that the
 * program wakes by then and calls [SshServer.processLogins].
 */
public fun startSshServer(
    port: String,
    hostkey: String,
    maxConnections: Int,
    clock: () -> Duration,
    events: LoginListener,
    wakeAt: (Duration) -> Unit,
): SshServer? {
    val server = LibSshServer(port, hostkey, maxConnections, clock, events, wakeAt)
    if (server.tryStartListening()) return server
    server.stop()
    return null
}
