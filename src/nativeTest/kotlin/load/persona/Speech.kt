package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.POEM_LINES
import kotlin.random.Random

/**
 * What one client says: the lines of the poem in order from a place of its own, and from the start again at the end.
 * A client's line comes back only after all of them, so the count of what arrived can tell a message by its sender
 * and its text.
 */
internal class Speech(random: Random) {
    private var next = random.nextInt(POEM_LINES.size)

    /** Returns the next line to say. */
    fun nextLine(): String = POEM_LINES[next].also { next = (next + 1) % POEM_LINES.size }
}
