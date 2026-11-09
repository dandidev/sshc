package io.github.dandidev.sshc.ssh

/**
 * The SSH server as its event loop sees it: where new clients come from, and the one place to wait.
 *
 * It exists so that the event loop never touches libssh: listening, accepting and waiting stay behind
 * this contract, and tests can put a fake in its place. Each client it accepts is a [ClientSession].
 */
interface SshServer {
    /**
     * Waits until there's something to do, or for at most [timeoutMs] milliseconds; 0 doesn't wait. It wakes for
     * a new client, a client logging in that sent something, a chatting session, or an fd passed to
     * [wakeWhenReadable]. While it waits, chatting sessions report what happened on their channels.
     */
    fun waitForActivity(timeoutMs: Int)

    /** The next client waiting to connect, or null if there is none. */
    fun acceptOrNull(): ClientSession?

    /** From now on, [waitForActivity] also wakes when [fd] becomes readable, as the shutdown pipe does. */
    fun wakeWhenReadable(fd: Int)

    /** Stops listening and frees everything. Every session must have been closed before. */
    fun close()
}

/**
 * Starts listening on [port] with the host key in the file [hostkey], and returns the server, or null if it
 * can't run at all; [onError] gets what goes wrong, now or while accepting clients later.
 */
fun openSshServer(port: String, hostkey: String, onError: (String) -> Unit): SshServer? {
    val server = LibsshServer(port, hostkey, onError)
    if (server.tryListen()) return server
    server.close()
    return null
}
