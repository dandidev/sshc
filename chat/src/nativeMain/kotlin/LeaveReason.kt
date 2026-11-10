package io.github.dandidev.sshc.chat

/**
 * Why a user left the chat.
 *
 * It's what whoever runs the chat needs to know at the end: whether the user went on their own, or broke
 * a rule, and which. The user has already been told, where there was something to tell.
 */
public enum class LeaveReason {
    /** The user asked to go, with `/quit` or the end of their input. */
    QUIT,

    /** The connection was lost, or ended from the other end. */
    CONNECTION_LOST,

    /** The user's name holds what a terminal could act on: they never entered. */
    INVALID_NAME,

    /** The user kept sending messages over the limit. */
    FLOODING,

    /** The user sent more than their connection could keep. */
    INPUT_OVERFLOW,

    /** The user left too much output unread. */
    NOT_READING,
}
