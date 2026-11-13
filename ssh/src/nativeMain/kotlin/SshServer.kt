package io.github.dandidev.sshc.ssh

import io.github.dandidev.sshc.ssh.internal.LibSshServer
import kotlin.time.Duration

/** The SSH server as the program sees it: logged-in clients and the one place to wait; libssh and logins stay behind it. */
public interface SshServer {
    /** At most [timeoutMs], 0 doesn't wait; chatting clients' callbacks run meanwhile. */
    public fun waitForActivity(timeoutMs: Int)

    /** Returns the clients whose login is done; each is the program's from then on. */
    public fun advanceLogins(): List<SshClient>

    /** Then the next [waitForActivity] shouldn't wait. */
    public val hasMoreLoginWork: Boolean

    /** As for the shutdown pipe. */
    public fun wakeWhenReadable(fd: Int)

    /** Every client must have been closed before. */
    public fun close()
}

/** Null if the server can't run; [maxConnections] counts logins in progress too. */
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
