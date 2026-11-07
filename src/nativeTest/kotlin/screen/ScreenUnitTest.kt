package io.github.dandidev.sshc.screen

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Reading a captured screen and telling how it differs from the expected one. */
class ScreenUnitTest {
    @Test
    fun `a capture drops spaces at the end of rows and the empty rows below`() {
        assertEquals(Screen(listOf("bob: hi", "", "alice: yo")), Screen.of("bob: hi   \n\nalice: yo\n\n\n"))
    }

    @Test
    fun `rows that are exactly the same are counted`() {
        val screen = Screen.of("alice: hi", "alice: hi there", "alice: hi")
        assertEquals(2, screen.count("alice: hi"))
        assertEquals(0, screen.count("bob: hi"))
    }

    @Test
    fun `the last row is the lowest one with text`() {
        assertEquals("bob: typing", Screen.of("alice: hi\nbob: typing\n\n").lastRow)
        assertNull(Screen.of("").lastRow)
    }

    @Test
    fun `the same screen has no difference`() {
        assertNull(Screen.of("a", "b").differenceOrNull(Screen.of("a", "b  ")))
    }

    @Test
    fun `a difference shows both screens and marks the rows that differ`() {
        val difference = Screen.of("a", "x", "c").differenceOrNull(Screen.of("a", "b"))
        val lines = difference!!.lines()
        assertEquals(4, lines.size, difference)
        assertTrue(lines[1].startsWith("  a"), difference)
        assertTrue(lines[2].startsWith("> b") && lines[2].endsWith("| x"), difference)
        assertTrue(lines[3].startsWith("> ~") && lines[3].endsWith("| c"), difference)
    }
}
