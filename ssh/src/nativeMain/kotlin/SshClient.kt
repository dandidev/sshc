package io.github.dandidev.sshc.ssh

/**
 * A client that has logged in: who it is, the channel it chats on, and its connection.
 *
 * It's what the server hands over once a login is done, so the program never sees how the login went.
 * The program owns it from then on and must [close] it, which also tells the server that the connection
 * no longer counts.
 */
interface SshClient {
    /** The client's numeric address, or "unknown", which the limits count as one source. */
    val clientIp: String

    /** The SSH user name the client logged in with, as it sent it. */
    val username: String

    /** The fingerprint of the key the client proved, "SHA256:...". */
    val fingerprint: String

    /** The channel the client chats on, with its shell started. */
    val channel: SshChannel

    /** Whether the socket still works. A dropped socket gives no other signal. */
    val isConnected: Boolean

    /**
     * Lets the server's shared wait serve the whole connection, where until now it only watched the socket.
     * Call it once the channel's waiting bytes are read: reading polls, and only then is that poll its own.
     */
    fun joinWatcher()

    /** Frees everything the connection holds. Nothing may be called after it. */
    fun close()
}
