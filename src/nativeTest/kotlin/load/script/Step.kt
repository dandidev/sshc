package io.github.dandidev.sshc.load.script

import kotlin.time.Duration

/** One thing a simulated client does or waits for. A script is a list of these; it says what happens, not how. */
internal sealed interface Step {
    /** Does nothing for [duration], counted from the end of the step before. */
    data class Wait(val duration: Duration) : Step

    /** Does nothing until [at] after the start of the run; if that has passed, it takes no time. */
    data class WaitUntil(val at: Duration) : Step

    /** Opens a connection and logs in. */
    data object Connect : Step

    /** Says [text] in the room. */
    data class Say(val text: String) : Step

    /** Asks to leave, as a person typing `/quit`. */
    data object Quit : Step

    /** Ends the connection without any goodbye, as a crash or a lost network does. */
    data object Vanish : Step

    /** Ends the connection with a reset instead of a normal close. */
    data object Reset : Step
}
