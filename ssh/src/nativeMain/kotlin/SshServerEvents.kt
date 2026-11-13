package io.github.dandidev.sshc.ssh

/** What the server tells the program about logins, for its log; on the server's thread, returning at once. */
public interface SshServerEvents {
    /** The login goes on to the channel and the shell. */
    public fun onAuthenticated(username: String, fingerprint: String)

    /** The login broke a rule and was closed. */
    public fun onLoginDropped(clientIp: String, reason: LoginDropReason)

    /** Only the log needs to know. */
    public fun onError(text: String)
}

/** Why the server threw a client out during its login. */
public enum class LoginDropReason {
    TOO_MANY_CONNECTIONS,
    LOGIN_TIMEOUT,
    TOO_MANY_AUTH_REQUESTS,
}
