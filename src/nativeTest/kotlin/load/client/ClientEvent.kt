package io.github.dandidev.sshc.load.client

/** Why a client is out of the chat. */
internal enum class LeaveCause { QUIT, VANISH, RESET, LOST }

/** Why a client cannot go on. */
internal enum class FailureKind {
    /** Its login failed. */
    LOGIN,

    /** The login was done, and no welcome came. */
    WELCOME,

    /** Its connection ended by itself, and it could not log in again. */
    LOST,

    /** The connection did not close after its quit. */
    QUIT,
}

/** What a simulated client did, for the model of the chat and the count of what should arrive. */
internal sealed interface ClientEvent {
    /** The name of the client in its script. */
    val client: String

    /** The login is done and the welcome has come: the client is in the room. */
    data class Joined(override val client: String) : ClientEvent

    /** The client said [text] in the room. */
    data class Said(override val client: String, val text: String) : ClientEvent

    /** The client is out of the chat, from now on, for [cause]; its connection may still be closing. */
    data class Left(override val client: String, val cause: LeaveCause) : ClientEvent

    /** The client's connection is gone, so nothing more can arrive on it. */
    data class Closed(override val client: String) : ClientEvent

    /** The client cannot go on, of [kind], and [reason] tells more. */
    data class Failed(override val client: String, val kind: FailureKind, val reason: String) : ClientEvent
}
