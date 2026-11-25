package io.github.dandidev.sshc.ssh.internal

import io.github.dandidev.sshc.ssh.RawUsername


/**
 * One client's SSH session as the login sees it, without libssh, so that tests can fake it. Each request from
 * [nextRequestOrNull] gets at most one answer; an unanswered one is dropped by the next call or by [close].
 */
internal interface SshSession {
    /** The client's numeric address and port, `ip:port`, or "unknown". */
    val clientAddress: String

    /** Whether the socket still works; a dropped socket gives no other signal. */
    val isConnected: Boolean

    /** libssh's explanation of the session's last error, or null if it has none. */
    val lastError: String?

    /** Continues the key exchange as far as the data so far allows, never waiting for more. */
    fun continueKeyExchange(): KeyExchangeStatus

    /** Offers only public key authentication, not passwords or the other methods. */
    fun allowOnlyPublicKeyAuth()

    /** Returns the client's next request, or null if none has arrived yet. */
    fun nextRequestOrNull(): SshRequest?

    /** Answers a probe: the client may sign with that key. */
    fun requestSignature()

    /** Accepts a signed key: the client is authenticated. */
    fun acceptAuthentication()

    /** Opens the channel the client asked for, which belongs to this session, or returns null. */
    fun acceptChannelOrNull(): SshChannel?

    /** Accepts the shell request: the client may start. */
    fun acceptShell()

    /** Refuses the request, the way libssh does by default. */
    fun rejectRequest()

    /**
     * Discards every later SSH request without a reply: libssh would keep each one nobody takes, so one client
     * could grow the server's memory without limit.
     */
    fun discardFurtherRequests()

    /**
     * Lets the shared Poller serve the whole session, where until now it only watched the socket. Call it
     * once the login is over: libssh polls the shared context while a login reads its requests, and would
     * blame this session for any other session's socket error.
     */
    fun joinPoller()

    /**
     * Reads what is waiting on the sessions in the shared poller, without waiting. Call it before writing: a write
     * runs libssh's poll on all of them, and if another connection has ended and no poll has read that yet, the
     * write fails the first session written twice, and the client ends as lost with no error.
     */
    fun pollNow()

    /** Frees the session, out of the poller first; nothing may be called after it. */
    fun close()
}

/** Where the key exchange stands, libssh's return codes as a closed set; [Failed] keeps libssh's explanation. */
internal sealed interface KeyExchangeStatus {
    data object Done : KeyExchangeStatus
    data object Pending : KeyExchangeStatus
    data class Failed(val error: String?) : KeyExchangeStatus
}

/**
 * A request a client makes during the login, read out of libssh's message, so the login decides on plain values. An
 * authentication request carries the user name the client sent, untrusted, empty if libssh gave none.
 */
internal sealed interface SshRequest {
    /** A request to authenticate, in any of the ways a client may try; each one counts towards the limit. */
    sealed interface Auth : SshRequest

    /** Public key authentication, the one kind the server accepts. */
    sealed interface PublicKeyAuth : Auth {
        /** A question whether a key may be used, asked before signing, so the client doesn't sign for nothing. */
        data class KeyQuery(val username: RawUsername) : PublicKeyAuth

        /** A key whose signature libssh has verified. */
        data class SignedKey(val username: RawUsername, val fingerprint: String) : PublicKeyAuth

        /** A verified key whose user name or fingerprint couldn't be read. */
        data object Unreadable : PublicKeyAuth

        /** A key whose signature libssh couldn't verify. */
        data class Unverified(val username: RawUsername) : PublicKeyAuth
    }

    /** Authentication with a password, which the server never accepts. */
    data class PasswordAuth(val username: RawUsername) : Auth

    /** Any other way to authenticate, such as `none` or keyboard-interactive. */
    data class OtherAuthMethod(val username: RawUsername) : Auth

    /** Opening a session channel, the one the chat runs on. */
    data object SessionChannel : SshRequest

    /** Starting a shell on the channel. */
    data object ShellRequest : SshRequest

    /** Running a command on the channel instead of a shell, which the server never allows. */
    data object ExecRequest : SshRequest

    /** Anything else, such as a pty or another kind of channel. */
    data object Other : SshRequest
}
