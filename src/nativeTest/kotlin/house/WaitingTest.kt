package io.github.dandidev.sshc.house

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The times of one wait for the club. */
class WaitingTest {
    private val waiting = Waiting(since = 2.seconds)

    @Test
    fun `the person is to be told after a while and only until they are`() {
        assertFalse(waiting.isToBeTold(2.seconds + WAITING_TOLD_AFTER - 1.milliseconds))
        assertTrue(waiting.isToBeTold(2.seconds + WAITING_TOLD_AFTER))
        waiting.markTold()
        assertFalse(waiting.isToBeTold(2.seconds + WAITING_TOLD_AFTER))
    }

    @Test
    fun `the wait is given up after the same while whether told or not`() {
        assertFalse(waiting.isGivenUp(2.seconds + GIVEN_UP_AFTER - 1.milliseconds))
        assertTrue(waiting.isGivenUp(2.seconds + GIVEN_UP_AFTER))
    }

    @Test
    fun `it is due to be told and then to be given up`() {
        assertEquals(2.seconds + WAITING_TOLD_AFTER, waiting.dueAt)
        waiting.markTold()
        assertEquals(2.seconds + GIVEN_UP_AFTER, waiting.dueAt)
    }
}
