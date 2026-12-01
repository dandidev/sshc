package io.github.dandidev.sshc.protection

import io.github.dandidev.sshc.chat.Fingerprint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val ALICE = Fingerprint("SHA256:alice")
private val BOB = Fingerprint("SHA256:bob")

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

    @Test
    fun `the allowance refills over time`() {
        repeat(2) { guard.check(ALICE) }
        now += 500.milliseconds
        assertEquals(FloodGuard.Verdict.Refused, guard.check(ALICE))
        now += 500.milliseconds
        assertEquals(FloodGuard.Verdict.Allowed, guard.check(ALICE))
        assertEquals(FloodGuard.Verdict.Refused, guard.check(ALICE))
    }

    @Test
    fun `refused messages do not delay the refill`() {
        repeat(2) { guard.check(ALICE) }
        now += 100.milliseconds
        assertEquals(FloodGuard.Verdict.Refused, guard.check(ALICE))
        now += 900.milliseconds
        assertEquals(FloodGuard.Verdict.Allowed, guard.check(ALICE))
    }

    @Test
    fun `a long idle time does not allow more than the burst`() {
        guard.check(ALICE)
        now += 1000.seconds
        val verdicts = List(5) { guard.check(ALICE) }
        assertEquals(2, verdicts.count { it == FloodGuard.Verdict.Allowed })
    }

    @Test
    fun `a key whose allowance is full again is forgotten when the table is full`() {
        val small = FloodGuard(clock = { now }, burst = 1, perSecond = 1.0, maxKeys = 2)
        small.check(Fingerprint("a"))
        now += 5.seconds
        small.check(Fingerprint("b"))
        small.check(Fingerprint("c")) // "a" has refilled and goes, "b" is still spent and stays
        assertEquals(2, small.keyCount)
        assertEquals(FloodGuard.Verdict.Refused, small.check(Fingerprint("b")))
    }

    @Test
    fun `the table stays bounded when every key is active`() {
        val small = FloodGuard(clock = { now }, burst = 1, perSecond = 1.0, maxKeys = 10)
        repeat(1000) { small.check(Fingerprint("key$it")) }
        assertTrue(small.keyCount <= 10)
    }
}
