package io.github.dandidev.sshc.ssh

/**
 * What the SSH server asks of the program that runs it, and what it tells it about logins.
 *
 * It exists because a few things the server meets belong to the program: how many connections it allows,
 * and what goes into its log. The server keeps everything SSH and asks or tells only these, on the thread
 * that drives it. Each call returns at once.
 */
public interface SshServerEvents {
    /**
     * Whether a new client at [clientIp] may start a login, given the [connectionsFromIp] and the
     * [totalConnections] the server already holds: logins in progress and clients handed over, until closed.
     */
    public fun mayConnect(clientIp: String, connectionsFromIp: Int, totalConnections: Int): Boolean

    /** The user [username] proved the key with [fingerprint]: the login goes on to the channel and the shell. */
    public fun onAuthenticated(username: String, fingerprint: String)

    /** The login of the client at [clientIp] broke a rule, for [reason], and was closed. */
    public fun onLoginDropped(clientIp: String, reason: LoginDropReason)

    /** Something went wrong that only the log needs to know, described by [text]. */
    public fun onError(text: String)
}

/** Why the server threw a client out during its login. */
public enum class LoginDropReason {
    LOGIN_TIMEOUT,
    TOO_MANY_AUTH_REQUESTS,
}
