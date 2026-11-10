package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.SshChannel

/**
 * One client's SSH session, as the login sees it.
 *
 * It exists so that the login's logic never touches libssh: the native side, with its handles and the order
 * in which they are freed, stays behind this interface, and tests can put a fake in its place. Once the
 * login is done, the program reaches the session only through the [io.github.dandidev.sshc.ssh.SshClient]
 * that [Logins] hands over.
 *
 * During the login, requests come one at a time from [nextRequestOrNull]. Each gets at most one answer:
 * [askForSignature], [acceptAuth], [acceptChannelOrNull], [acceptShell] or [refuse]. One left unanswered
 * is dropped by the next [nextRequestOrNull] or by [close].
 */
internal interface SshSession {
    /** The client's numeric address, or "unknown", which the limits count as one source. */
    val clientIp: String

    /** Whether the socket still works. A dropped socket gives no other signal. */
    val isConnected: Boolean

    /** Does what the client's data so far allows of the key exchange, without waiting for more. */
    fun continueKeyExchange(): KeyExchangeStatus

    /** Offers the client public key authentication only. */
    fun allowOnlyPublicKeyAuth()

    /** The client's next request, or null if none has arrived yet. */
    fun nextRequestOrNull(): SshRequest?

    /** Answers a public key probe: the key may be used, so the client should sign with it. */
    fun askForSignature()

    /** Answers a signed public key: the client is authenticated. */
    fun acceptAuth()

    /** Opens the channel the client asked for, which belongs to this session, or returns null if it can't. */
    fun acceptChannelOrNull(): SshChannel?

    /** Answers the shell request: the client may start. */
    fun acceptShell()

    /** Says no to the request, the way libssh does by default. */
    fun refuse()

    /**
     * From now on, throws away every SSH request without a reply. After the login nobody takes them, and
     * libssh would otherwise keep them all, so one client could grow the server's memory without limit.
     */
    fun discardRequests()

    /**
     * Lets the shared ActivityWatcher serve the whole session, where until now it only watched the socket. Call it
     * once the login is over: libssh polls the shared context while a login reads its requests, and would
     * blame this session for any other session's socket error.
     */
    fun joinWatcher()

    /** Frees everything the session holds, taking it out of the watcher first. Nothing may be called after it. */
    fun close()
}

/**
 * Where the key exchange stands after a step.
 *
 * It replaces libssh's return codes, so the login decides on a closed set of answers. [Failed] keeps
 * libssh's explanation for the log, if it gave one.
 */
internal sealed interface KeyExchangeStatus {
    data object Done : KeyExchangeStatus
    data object Pending : KeyExchangeStatus
    data class Failed(val error: String?) : KeyExchangeStatus
}

/**
 * What a client asks for during the login, already read out of libssh's message.
 *
 * It lets the login decide on plain values: which requests count towards the auth limit, and what each
 * phase accepts, is the login's business, not the native side's.
 */
internal sealed interface SshRequest {
    /** Public key authentication, the one kind the server accepts and counts. */
    sealed interface PublicKeyAuth : SshRequest {
        /** May this key be used? Asked before signing, so the client doesn't sign for nothing. */
        data object Probe : PublicKeyAuth

        /** A key whose signature libssh has verified, by the user [username] with the key [fingerprint]. */
        data class Signed(val username: String, val fingerprint: String) : PublicKeyAuth

        /** A verified key whose user name or fingerprint couldn't be read. */
        data object Unreadable : PublicKeyAuth

        /** A key whose signature libssh couldn't verify. */
        data object Unverified : PublicKeyAuth
    }

    /** Any other way to authenticate, such as a password. */
    data object OtherAuth : SshRequest

    /** Opening a session channel, the one the chat runs on. */
    data object SessionChannel : SshRequest

    /** Starting a shell on the channel. */
    data object Shell : SshRequest

    /** Anything else, such as a pty, `exec` or another kind of channel. */
    data object Other : SshRequest
}
