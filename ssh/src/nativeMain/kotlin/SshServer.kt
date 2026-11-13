package io.github.dandidev.sshc.ssh

import io.github.dandidev.sshc.ssh.internal.LibSshServer
import kotlin.time.Duration

/**
 * The SSH server as the program sees it: clients that have logged in, and the one place to wait.
 *
 * It exists so that the program never touches libssh or a login: listening, accepting, every step of a
 * login and its rules stay behind this contract, and tests can put a fake in its place. What it needs from
 * the program, and tells it, goes through [SshServerEvents].
 */
public interface SshServer {
    /**
     * Waits until there's something to do, or for at most [timeoutMs] milliseconds; 0 doesn't wait. It wakes for
     * a new client, a client logging in that sent something, a chatting client, or an fd passed to
     * [wakeWhenReadable]. While it waits, chatting clients report what happened on their channels.
     */
    public fun waitForActivity(timeoutMs: Int)

    /**
     * Lets in a waiting client if the server holds fewer connections than its limit, does what the logins' data
     * so far allows, and returns the clients whose login is done. Each is the program's from then on.
     */
    public fun advanceLogins(): List<SshClient>

    /** True if a login has more to do right away, so the next [waitForActivity] shouldn't wait. */
    public val hasMoreLoginWork: Boolean

    /** From now on, [waitForActivity] also wakes when [fd] becomes readable, as the shutdown pipe does. */
    public fun wakeWhenReadable(fd: Int)

    /** Closes the logins in progress, stops listening and frees everything. Every client must have been closed before. */
    public fun close()
}

/**
 * Starts listening on [port] with the host key in the file [hostkey], and returns the server, or null if it
 * can't run at all. It holds at most [maxConnections], logins in progress and handed-over clients alike, and
 * drops the ones beyond. The logins' deadlines run on [clock]; [events] hears what belongs to the program,
 * including what goes wrong, now or later.
 */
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
