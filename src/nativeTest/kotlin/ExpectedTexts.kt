package io.github.dandidev.sshc

// What a person reads, as the tests of the program expect it: they see only what the screen writes.

private const val NICK_RULE = "only visible characters, at most 24, no space at either end and no * at the start"

internal const val NICK_NOT_ALLOWED_NOTICE = "* this name is not allowed ($NICK_RULE), please connect with another one"
internal const val TOO_MANY_MESSAGES_NOTICE = "* too many messages, this one was not sent"
internal const val INPUT_OVERFLOW_NOTICE = "* disconnected: too much input"
internal const val ALREADY_LOGGED_IN_NOTICE = "* you are already logged in, please try again in a minute"
internal const val SHUTDOWN_NOTICE = "* server shutting down"
