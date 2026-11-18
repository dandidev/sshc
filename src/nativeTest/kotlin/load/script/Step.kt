package io.github.dandidev.sshc.load.script

import kotlin.time.Duration

/** Where a client goes with `/go`: the room, or the private room with one other user. */
internal sealed interface Destination {
    data object Main : Destination

    /** The private room with the user whose nick is [nick]. */
    data class Private(val nick: String) : Destination
}

/** One thing a simulated client does or waits for. A script is a list of these; it says what happens, not how. */
internal sealed interface Step {
    /** Does nothing for [duration], counted from the end of the step before. */
    data class Wait(val duration: Duration) : Step

    /** Does nothing until [at] after the start of the run; if that has passed, it takes no time. */
    data class WaitUntil(val at: Duration) : Step

    /** Opens a connection and logs in. */
    data object Connect : Step

    /** Says [text] in the room the client is in. */
    data class Say(val text: String) : Step

    /** Says [text] to the user whose nick is [nick], which opens their private room if there is none. */
    data class SayPrivately(val nick: String, val text: String) : Step

    /** Goes to [destination]. */
    data class GoTo(val destination: Destination) : Step

    /** Asks to leave, as a person typing `/quit`. */
    data object Quit : Step

    /** Ends the connection without any goodbye, as a crash or a lost network does. */
    data object Vanish : Step

    /** Ends the connection with a reset instead of a normal close. */
    data object Reset : Step
}
