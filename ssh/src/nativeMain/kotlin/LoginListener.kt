package io.github.dandidev.sshc.ssh

/** The program's listener for login events, for its log; called on the server's thread, returning at once. */
public interface LoginListener {
    /** Reports [event], one of the things that happen during a login, as it happens. */
    public fun loginEvent(event: LoginEvent)

    /** Reports an error that only the log needs to know. */
    public fun error(text: String)
}

/**
 * Something that happened during the login of the client at [clientAddress], the client's `ip:port`. Each login that
 * doesn't hand over a client ends with one [Failed] or [Rejected].
 */
public sealed interface LoginEvent {
    public val clientAddress: String

    /**
     * The client asked to authenticate as [sshUsername], untrusted, and the server answered with [result];
     * [keyFingerprint] is the key's once its signature is verified, otherwise null.
     */
    public data class Auth(
        override val clientAddress: String,
        val sshUsername: RawUsername,
        val keyFingerprint: String?,
        val result: AuthResult,
    ) : LoginEvent

    /** The client, authenticated as [sshUsername] with [keyFingerprint], asked for [request], which was refused. */
    public data class RequestRefused(
        override val clientAddress: String,
        val sshUsername: RawUsername,
        val keyFingerprint: String,
        val request: RefusedRequest,
    ) : LoginEvent

    /** The login ended without breaking a rule, at [end], with libssh's [error] if it gave one, otherwise null. */
    public data class Failed(override val clientAddress: String, val end: LoginEnd, val error: String?) : LoginEvent

    /** The server threw the client out during its login, for [reason]. */
    public data class Rejected(override val clientAddress: String, val reason: LoginRejection) : LoginEvent
}

/** How the server answered a request to authenticate. */
public enum class AuthResult {
    PASSWORD_REFUSED,
    METHOD_REFUSED,
    KEY_OFFERED,
    KEY_REFUSED,
    KEY_ACCEPTED,
}

/** What an authenticated client asked for instead of a session channel and a shell. */
public enum class RefusedRequest {
    EXEC,
    OTHER,
}

/** Where a login ended that broke no rule and handed over no client. */
public enum class LoginEnd {
    /** The client went away before the key exchange was done, as a port scan does. */
    CLOSED_BEFORE_SSH,

    /** The key exchange failed, as with a client that doesn't speak SSH or shares no algorithm. */
    KEX_FAILED,

    /** The client went away after the key exchange. */
    CLOSED_DURING_LOGIN,

    /** The server couldn't go on: a verified key it couldn't read, or a channel it couldn't open. */
    LOGIN_ERROR,
}

/** Why the server threw a client out during its login. */
public enum class LoginRejection {
    TOO_MANY_CONNECTIONS,
    LOGIN_TIMEOUT,
    TOO_MANY_AUTH_REQUESTS,
}
