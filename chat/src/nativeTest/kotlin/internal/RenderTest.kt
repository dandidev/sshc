package io.github.dandidev.sshc.chat.internal

import io.github.dandidev.sshc.terminal.Span
import io.github.dandidev.sshc.terminal.StyledText
import io.github.dandidev.sshc.terminal.TextColor
import kotlin.test.Test
import kotlin.test.assertEquals

/** The words and colors a person sees for each chat event. */
class RenderTest {
    private val alice = Profile("alice", NickColor.RED)
    private val name = Span("alice", TextColor.RED)
    private val fingerprint = "SHA256:atfHV/yeRd+dZg"

    @Test
    fun `renders every event`() {
        assertEquals(StyledText(Span("Welcome, "), name, Span("! Type /help for commands.")), render(ChatEvent.Welcome(alice)))
        assertEquals(StyledText(Span("* "), name, Span(" (atfHV/ye) joined")), render(ChatEvent.Joined(alice, fingerprint)))
        assertEquals(StyledText(Span("* "), name, Span(" (atfHV/ye) left")), render(ChatEvent.Left(alice, fingerprint)))
        assertEquals(StyledText(name, Span(": hi")), render(ChatEvent.Said(alice, "hi")))
        assertEquals(StyledText(Span("* old (atfHV/ye) is now "), name), render(ChatEvent.Renamed("old", fingerprint, alice)))
        assertEquals(StyledText(Span("* name 'bob' is taken")), render(ChatEvent.NickTaken("bob")))
        assertEquals(StyledText(Span("* unknown color — try: red, blue")), render(ChatEvent.UnknownColor(listOf("red", "blue"))))
        assertEquals(StyledText(Span("* color set to red")), render(ChatEvent.ColorSet("red")))
    }

    @Test
    fun `prompt is the colored nick and a colon`() {
        assertEquals(StyledText(name, Span(": ")), promptOf(alice))
    }

    @Test
    fun `every color has its own color on the terminal`() {
        val colors = NickColor.entries.map { colored(Profile("x", it)).color }
        assertEquals(colors.size, colors.toSet().size)
    }
}
