package io.github.dandidev.sshc

import kotlin.time.Duration

// The messages a person may send to the room: a burst, then a steady rate.
const val MESSAGE_BURST = 8
const val MESSAGES_PER_SECOND = 1.0

// Someone who keeps going after this many refused messages isn't just pasting a long text.
const val MAX_REFUSED_IN_A_ROW = 100

// How many keys' refusals it keeps at most: a key needs a connection to get one, so this is ample.
private const val MAX_TRACKED_REFUSALS = 4096

/** What the flood guard counts by. */
internal enum class FloodCounting {
    /** Each session has its own allowance: two windows with the same key count apart. */
    PER_SESSION,

    /** Each person's key has one allowance, however many sessions use it, and a new login doesn't reset it. */
    PER_KEY,
}

/**
 * The one protection against too many messages: how many a person may send, and when they are flooding.
 *
 * It exists so that the rule has one home, apart from the people it watches. It counts by a key its caller
 * gives, one for each session or one for each person's key, as [FloodCounting] says. The rate is
 * [MESSAGE_BURST] at once, then [MESSAGES_PER_SECOND]; [maxRefusedInARow] refused in a row make a person
 * flooding. It reads the time from [clock]. Reactor thread only.
 */
internal class FloodGuard(
    private val clock: () -> Duration,
    burst: Int = MESSAGE_BURST,
    perSecond: Double = MESSAGES_PER_SECOND,
    private val maxRefusedInARow: Int = MAX_REFUSED_IN_A_ROW,
) {
    /** What becomes of one more message. */
    sealed interface Verdict {
        /** It may go to the room. */
        data object Allowed : Verdict

        /** It may not; the person stays. */
        data object Refused : Verdict

        /** It may not, and the person has had too many refused in a row: they have to go. */
        data object Flooding : Verdict
    }

    private val rates = PerSourceLimiter(burst, perSecond)
    private val refusedInARow = mutableMapOf<String, Int>()

    /** Takes one message from the allowance counted under [key], and says what becomes of it. */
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
