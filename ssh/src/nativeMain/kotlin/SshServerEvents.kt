package io.github.dandidev.sshc.ssh

/** The program's listener for login events, for its log; called on the server's thread, returning at once. */
public interface SshServerEvents {
    /** Reports a proven key; the login goes on to the channel and the shell. */
    public fun onAuthenticated(username: String, fingerprint: String)

    /** Reports a login that broke a rule and was closed. */
    public fun onLoginDropped(clientIp: String, reason: LoginDropReason)

    /** Reports an error that only the log needs to know. */
    public fun onError(text: String)
}

/** Why the server threw a client out during its login. */
public enum class LoginDropReason {
    TOO_MANY_CONNECTIONS,
    LOGIN_TIMEOUT,
    TOO_MANY_AUTH_REQUESTS,
}
