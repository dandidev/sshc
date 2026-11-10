package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val ALICE = "SHA256:alice"
private const val BOB = "SHA256:bob"

/** The one rule for how many messages a person may send, counted by the key's fingerprint. */
class FloodGuardTest {
    private var now = Duration.ZERO
    private val guard = FloodGuard(clock = { now }, burst = 2, perSecond = 1.0, maxRefusedInARow = 3)

    @Test
    fun `a burst is allowed and then a message is refused`() {
        assertEquals(FloodGuard.Verdict.Allowed, guard.check(ALICE))
        assertEquals(FloodGuard.Verdict.Allowed, guard.check(ALICE))
        assertEquals(FloodGuard.Verdict.Refused, guard.check(ALICE))
    }

    @Test
    fun `too many refused in a row is flooding`() {
        repeat(2) { guard.check(ALICE) }
        assertEquals(FloodGuard.Verdict.Refused, guard.check(ALICE))
        assertEquals(FloodGuard.Verdict.Refused, guard.check(ALICE))
        assertEquals(FloodGuard.Verdict.Flooding, guard.check(ALICE))
    }

    @Test
    fun `an allowed message starts the count of refusals afresh`() {
        repeat(2) { guard.check(ALICE) }
        repeat(2) { assertEquals(FloodGuard.Verdict.Refused, guard.check(ALICE)) }
        now += 1.seconds
        assertEquals(FloodGuard.Verdict.Allowed, guard.check(ALICE))
        repeat(2) { assertEquals(FloodGuard.Verdict.Refused, guard.check(ALICE)) }
    }

    @Test
    fun `each key has its own allowance`() {
        repeat(2) { guard.check(ALICE) }
        assertEquals(FloodGuard.Verdict.Refused, guard.check(ALICE))
        assertEquals(FloodGuard.Verdict.Allowed, guard.check(BOB))
    }
}
