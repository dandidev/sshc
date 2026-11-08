package io.github.dandidev.sshc

/**
 * One client's SSH session, as the login and the connection see it.
 *
 * It exists so that their logic never touches libssh: the native side, with its handles and the order in
 * which they are freed, stays behind this contract, and tests can put a fake in its place.
 */
internal interface ClientSession {
    /** The client's numeric address, or "unknown", which the limits count as one source. */
    val clientIp: String

    /** Whether the socket still works. A dropped socket gives no other signal. */
    val isConnected: Boolean

    /**
     * From now on, throws away every SSH request without a reply. After the login nobody takes them, and
     * libssh would otherwise keep them all, so one client could grow the server's memory without limit.
     */
    fun discardRequests()

    /**
     * Lets the shared poller serve the whole session, where until now it only watched the socket. Call it
     * once the login is over: libssh polls the shared context while a login reads its requests, and would
     * blame this session for any other session's socket error.
     */
    fun joinPoller()

    /** Frees everything the session holds, taking it out of the poller first. Nothing may be called after it. */
    fun close()
}
