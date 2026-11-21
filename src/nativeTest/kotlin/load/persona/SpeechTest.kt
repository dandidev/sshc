package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.POEM_LINES
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpeechTest {
    @Test
    fun `a client says the poem's lines in order from where it starts and begins again at the end`() {
        val speech = Speech(Random(3))
        val first = speech.nextLine()
        val start = POEM_LINES.indexOf(first)
        val said = List(POEM_LINES.size * 2) { speech.nextLine() }
        assertEquals(List(POEM_LINES.size * 2) { POEM_LINES[(start + 1 + it) % POEM_LINES.size] }, said)
    }

    @Test
    fun `clients start in different places`() {
        val starts = (1..30).map { Speech(Random(it)).nextLine() }.toSet()
        assertTrue(starts.size > 5, "$starts")
    }
}
