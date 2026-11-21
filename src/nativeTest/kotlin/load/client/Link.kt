package io.github.dandidev.sshc.load.client

/**
 * The line between a client and the server: what arrives on it, whether it still lives, and the ways it can end.
 * It never waits for the server, so one thread can serve every client. Whoever opened it closes it, with [close].
 */
internal interface Link {
    /** The nick the server gave in its welcome, or null before the welcome has arrived. */
    val nick: String?

    /** Whether the line still lives. */
    val isConnected: Boolean

    /** The socket to wait on. */
    val socketFd: Int

    /** Gives [onLine] each whole line that has arrived, and notes the welcome and the end of the line. */
    fun receiveAvailable(onLine: (String) -> Unit)

    /** Ends the line without any goodbye. */
    fun vanish()

    /** Ends the line with a reset instead of a normal close. */
    fun reset()

    /** Frees the line; the run does it when nothing can reuse its socket by mistake. */
    fun close()
}
