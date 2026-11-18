package io.github.dandidev.sshc.load.client

/**
 * One client's connection to the server as the load run uses it: it sends what a person types, reads what arrives
 * and can end in the ways a connection ends. It never waits for the server, so one thread can serve every client.
 * Whoever opened it closes it, with [close].
 */
internal interface Connection {
    /** The nick the server gave in its welcome, or null before the welcome has arrived. */
    val nick: String?

    /** Whether the connection still lives. */
    val isConnected: Boolean

    /** The socket to wait on. */
    val socketFd: Int

    /** Sends [text] as a line typed in the room the client is in. */
    fun say(text: String)

    /** Sends [text] as a private message to the user with the nick [nick]. */
    fun sayPrivately(nick: String, text: String)

    /** Goes back to the main room, as `/go #main`. */
    fun goToMain()

    /** Goes to the private room with the user with the nick [nick], as `/go @nick`. */
    fun goToPrivate(nick: String)

    /** Asks to leave, as `/quit`. */
    fun quit()

    /** Ends the connection without any goodbye. */
    fun vanish()

    /** Ends the connection with a reset instead of a normal close. */
    fun reset()

    /** Gives [onLine] each whole line that has arrived, and notes the welcome and the end of the connection. */
    fun receiveAvailable(onLine: (String) -> Unit)

    /** Frees the connection; the run does it when nothing can reuse its socket by mistake. */
    fun close()
}
