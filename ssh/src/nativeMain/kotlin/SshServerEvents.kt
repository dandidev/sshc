package io.github.dandidev.sshc.ssh

/**
 * What the SSH server tells the program that runs it about logins.
 *
 * It exists because what goes into the log belongs to the program. The server keeps everything SSH and tells
 * only these, on the thread that drives it. Each call returns at once.
 */
public interface SshServerEvents {
    /** The user [username] proved the key with [fingerprint]: the login goes on to the channel and the shell. */
    public fun onAuthenticated(username: String, fingerprint: String)

    /** The login of the client at [clientIp] broke a rule, for [reason], and was closed. */
    public fun onLoginDropped(clientIp: String, reason: LoginDropReason)

    /** Something went wrong that only the log needs to know, described by [text]. */
    public fun onError(text: String)
}

/** Why the server threw a client out during its login. */
public enum class LoginDropReason {
    TOO_MANY_CONNECTIONS,
    LOGIN_TIMEOUT,
    TOO_MANY_AUTH_REQUESTS,
}
