package io.github.dandidev.sshc.ssh.internal


/**
 * A client's SSH session as the login sees it, without libssh, so tests can fake it. Each request from
 * [nextRequestOrNull] gets at most one answer; an unanswered one is dropped by the next call or by [close].
 */
internal interface SshSession {
    /** The numeric address, or "unknown". */
    val clientIp: String

    /** A dropped socket gives no other signal. */
    val isConnected: Boolean

    /** Never waits for more data. */
    fun continueKeyExchange(): KeyExchangeStatus

    /** Passwords and the other methods are not offered. */
    fun allowOnlyPublicKeyAuth()

    /** Null if none has arrived yet. */
    fun nextRequestOrNull(): SshRequest?

    /** Answers a probe: the client may sign with that key. */
    fun askForSignature()

    /** The client is authenticated. */
    fun acceptAuth()

    /** The channel belongs to this session. */
    fun acceptChannelOrNull(): SshChannel?

    /** The client may start. */
    fun acceptShell()

    /** The way libssh does by default. */
    fun refuse()

    /** Without a reply: libssh would keep every request nobody takes, so one client could grow memory without limit. */
    fun discardRequests()

    /**
     * Lets the shared ActivityWatcher serve the whole session, where until now it only watched the socket. Call it
     * once the login is over: libssh polls the shared context while a login reads its requests, and would
     * blame this session for any other session's socket error.
     */
    fun joinWatcher()

    /** Out of the watcher first; nothing may be called after it. */
    fun close()
}

/** Libssh's return codes as a closed set; [Failed] keeps libssh's explanation for the log. */
internal sealed interface KeyExchangeStatus {
    data object Done : KeyExchangeStatus
    data object Pending : KeyExchangeStatus
    data class Failed(val error: String?) : KeyExchangeStatus
}

/** A login request read out of libssh's message, so the login decides on plain values. */
internal sealed interface SshRequest {
    /** Public key authentication, the one kind the server accepts and counts. */
    sealed interface PublicKeyAuth : SshRequest {
        /** May this key be used? Asked before signing, so the client doesn't sign for nothing. */
        data object Probe : PublicKeyAuth

        /** libssh has verified the signature. */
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
