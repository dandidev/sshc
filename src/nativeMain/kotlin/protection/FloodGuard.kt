package io.github.dandidev.sshc.protection

import io.github.dandidev.sshc.club.Fingerprint
import kotlin.time.Duration
import kotlin.time.DurationUnit

// The messages a person may send to the room: a burst, then a steady rate.
internal const val MESSAGE_BURST = 8
internal const val MESSAGES_PER_SECOND = 1.0

// Someone who keeps going after this many refused messages isn't just pasting a long text.
internal const val MAX_REFUSED_IN_A_ROW = 100

// How many keys it keeps at most: a key needs a connection to be counted, so this is ample.
private const val MAX_TRACKED_KEYS = 4096

/**
 * The one protection against too many messages: [burst] at once, then [perSecond], and flooding after
 * [maxRefusedInARow] refused in a row, counted for each key. A key is forgotten once its allowance is full again,
 * which loses nothing, and the table of keys is bounded by [maxKeys]. Reactor thread only.
 */
internal class FloodGuard(
    private val clock: () -> Duration,
    private val burst: Int = MESSAGE_BURST,
    private val perSecond: Double = MESSAGES_PER_SECOND,
    private val maxRefusedInARow: Int = MAX_REFUSED_IN_A_ROW,
    private val maxKeys: Int = MAX_TRACKED_KEYS,
) {
    /** What becomes of one more message. */
    sealed interface Verdict {
        data object Allowed : Verdict

        /** A refused message; the person stays. */
        data object Refused : Verdict

        /** A refused message after too many in a row: the person has to go. */
        data object Flooding : Verdict
    }

    // What a key has left: the messages it may still send, counted at [countedAt], and the refused ones in a row.
    private class Allowance(var tokens: Double, var countedAt: Duration, var refusedInARow: Int = 0)

    private val allowances = mutableMapOf<Fingerprint, Allowance>()

    /** How many keys are kept now. */
    val keyCount: Int get() = allowances.size

    /** Takes one message from [key]'s allowance and returns what becomes of it. */
    fun check(key: Fingerprint): Verdict {
        val now = clock()
        if (key !in allowances && allowances.size >= maxKeys) forgetIdle(now)
        val allowance = allowances.getOrPut(key) { Allowance(burst.toDouble(), now) }
        val elapsed = (now - allowance.countedAt).toDouble(DurationUnit.SECONDS)
        allowance.tokens = minOf(burst.toDouble(), allowance.tokens + elapsed * perSecond)
        allowance.countedAt = now
        if (allowance.tokens >= 1.0) {
            allowance.tokens -= 1.0
            allowance.refusedInARow = 0
            return Verdict.Allowed
        }
        allowance.refusedInARow++
        if (allowance.refusedInARow < maxRefusedInARow) return Verdict.Refused
        allowance.refusedInARow = 0
        return Verdict.Flooding
    }

    private fun forgetIdle(now: Duration) {
        val fullRefill = burst / perSecond
        allowances.values.removeAll { (now - it.countedAt).toDouble(DurationUnit.SECONDS) >= fullRefill }
        // Every key is active: resetting beats refusing newcomers on a table an attacker filled.
        if (allowances.size >= maxKeys) allowances.clear()
    }
}
