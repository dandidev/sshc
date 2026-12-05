package io.github.dandidev.sshc.house

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The lines of one person that wait for the club. */
class WaitingLinesTest {
    private var now = Duration.ZERO
    private val lines = WaitingLines { now }

    @Test
    fun `an answer is for the oldest line which is returned only if it was told to wait`() {
        lines.add("one")
        now = WAITING_TOLD_AFTER
        lines.add("two")
        assertEquals(listOf("one"), lines.takeToTell())
        assertEquals(emptyList(), lines.takeToTell())
        assertEquals("one", lines.answered())
        assertNull(lines.answered())
        assertNull(lines.answered())
    }

    @Test
    fun `it is due when the next line is to be told and then when the oldest is given up`() {
        assertNull(lines.dueAt())
        lines.add("one")
        assertEquals(WAITING_TOLD_AFTER, lines.dueAt())
        now = 1.seconds
        lines.add("two")
        lines.takeToTell()
        assertEquals(1.seconds + WAITING_TOLD_AFTER, lines.dueAt())
        now = 2.seconds
        lines.takeToTell()
        assertEquals(LINE_GIVEN_UP_AFTER, lines.dueAt())
    }

    @Test
    fun `the oldest line makes them overdue and all are taken`() {
        lines.add("one")
        now = LINE_GIVEN_UP_AFTER - 1.seconds
        lines.add("two")
        assertFalse(lines.isOverdue)
        now = LINE_GIVEN_UP_AFTER
        assertTrue(lines.isOverdue)
        assertEquals(listOf("one", "two"), lines.takeAll())
        assertFalse(lines.isOverdue)
        assertNull(lines.dueAt())
    }
}
