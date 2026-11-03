package io.github.dandidev.sshc

/**
 * Why the server threw a client out.
 *
 * The rules themselves live where their data is, in [Admission], [Handshake], [ChatSession] and
 * [Connection]. This closed list is what makes them one system: every drop is logged the same way,
 * and [userMessage] holds what to tell the client, when there's a channel to tell it on.
 */
internal enum class DropReason(val userMessage: String? = null) {
    TOO_MANY_CONNECTIONS,
    LOGIN_TIMEOUT,
    TOO_MANY_LOGIN_ATTEMPTS,
    INVALID_NAME("* this name is not allowed, please connect with another one"),
    NO_TERMINAL("* this chat needs a terminal, please connect without -T"),
    FLOODING("* disconnected: too many messages"),
    NOT_READING,
}
