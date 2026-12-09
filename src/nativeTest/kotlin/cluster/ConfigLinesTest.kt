package io.github.dandidev.sshc.cluster

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The reading of `name=value` lines that the two config files share. */
class ConfigLinesTest {
    private val notes = mutableListOf<String>()

    private fun parse(text: String) = ConfigLines.parseOrNull(text, "some config", note = { notes += it })

    @Test
    fun `names and values are read with their spaces trimmed and comments and empty lines skipped`() {
        val lines = assertNotNull(parse("# a comment\n\n  a = 1 \nb=x=y\n"))
        assertEquals("1", lines.take("a"))
        assertEquals("x=y", lines.take("b"))
    }

    @Test
    fun `what is not taken is left`() {
        val lines = assertNotNull(parse("a=1\nb=2"))
        lines.take("a")
        assertEquals(mapOf("b" to "2"), lines.left())
        assertNull(lines.take("a"))
    }

    @Test
    fun `a line that is no name and value or a name given twice is turned down with the label`() {
        for (text in listOf("nonsense", "=5", "a=1\na=2")) {
            notes.clear()
            assertNull(parse(text), text)
            assertTrue(notes.single().startsWith("some config: "), "$notes")
        }
    }

    @Test
    fun `a time is read only inside its range`() {
        val range = 2.seconds..10.seconds
        assertEquals(5.seconds, ConfigLines.durationOrNull("5s", range))
        assertNull(ConfigLines.durationOrNull("1s", range))
        assertNull(ConfigLines.durationOrNull("fast", range))
    }
}
