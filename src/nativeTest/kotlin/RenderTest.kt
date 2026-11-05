package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals

/** The text a terminal shows for each chat event. */
class RenderTest {
    private val alice = Profile("alice", ChatColor.RED)
    private val paint = "\u001b[31malice\u001b[0m"
    private val fingerprint = "SHA256:atfHV/yeRd+dZg"

    @Test
    fun `renders every event`() {
        assertEquals("Welcome, $paint! Type /help for commands.", render(ChatEvent.Welcome(alice)))
        assertEquals("* $paint (atfHV/ye) joined", render(ChatEvent.Joined(alice, fingerprint)))
        assertEquals("* $paint (atfHV/ye) left", render(ChatEvent.Left(alice, fingerprint)))
        assertEquals("$paint: hi", render(ChatEvent.Said(alice, "hi")))
        assertEquals("* old (atfHV/ye) is now $paint", render(ChatEvent.Renamed("old", fingerprint, alice)))
        assertEquals("* name 'bob' is taken", render(ChatEvent.NickTaken("bob")))
        assertEquals("* unknown color — try: red, blue", render(ChatEvent.UnknownColor(listOf("red", "blue"))))
        assertEquals("* color set to red", render(ChatEvent.ColorSet("red")))
    }

    @Test
    fun `prompt is the colored nick and aColon`() {
        assertEquals("$paint: ", promptOf(alice))
    }

    @Test
    fun `every color has its own code`() {
        val codes = ChatColor.entries.map { colored(Profile("x", it)) }
        assertEquals(codes.size, codes.toSet().size)
    }
}
