package io.github.dandidev.sshc

import kotlin.time.Duration

// The messages a person may send to the room: a burst, then a steady rate.
const val MESSAGE_BURST = 8
const val MESSAGES_PER_SECOND = 1.0

// Someone who keeps going after this many refused messages isn't just pasting a long text.
const val MAX_REFUSED_IN_A_ROW = 100

// How many keys' refusals it keeps at most: a key needs a connection to get one, so this is ample.
private const val MAX_TRACKED_REFUSALS = 4096

/** What a message allowance belongs to: a session or a key. */
internal enum class FloodCounting {
    /** An allowance per session, so a new login starts afresh. */
    PER_SESSION,

    /** An allowance per key, which a new login doesn't reset. */
    PER_KEY,
}

/**
 * The one protection against too many messages: [MESSAGE_BURST] at once, then [MESSAGES_PER_SECOND], and flooding
 * after [maxRefusedInARow] refused in a row. Reactor thread only.
 */
internal class FloodGuard(
    private val clock: () -> Duration,
    burst: Int = MESSAGE_BURST,
    perSecond: Double = MESSAGES_PER_SECOND,
    private val maxRefusedInARow: Int = MAX_REFUSED_IN_A_ROW,
) {
    /** What becomes of one more message. */
    sealed interface Verdict {
        data object Allowed : Verdict

        /** A refused message; the person stays. */
        data object Refused : Verdict

        /** A refused message after too many in a row: the person has to go. */
        data object Flooding : Verdict
    }

    private val rates = PerSourceLimiter(burst, perSecond)
    private val refusedInARow = mutableMapOf<String, Int>()

    /** Takes one message from [key]'s allowance and returns what becomes of it. */
    fun check(key: String): Verdict {
        if (rates.tryTake(key, clock())) {
            refusedInARow.remove(key)
            return Verdict.Allowed
        }
        val refused = (refusedInARow[key] ?: 0) + 1
        if (refused >= maxRefusedInARow) {
            refusedInARow.remove(key)
            return Verdict.Flooding
        }
        // A table an attacker fills with many keys is reset rather than grown: only a few count at once.
        if (key !in refusedInARow && refusedInARow.size >= MAX_TRACKED_REFUSALS) refusedInARow.clear()
        refusedInARow[key] = refused
        return Verdict.Refused
    }
}
