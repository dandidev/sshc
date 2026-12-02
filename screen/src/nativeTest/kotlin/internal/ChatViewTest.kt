package io.github.dandidev.sshc.screen.internal

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.JoinRefusal
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.NickRefusal
import io.github.dandidev.sshc.chat.NickRules
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.screen.HelpEntry
import io.github.dandidev.sshc.screen.Notice
import io.github.dandidev.sshc.terminal.Span
import io.github.dandidev.sshc.terminal.StyledText
import io.github.dandidev.sshc.terminal.TextColor
import kotlin.test.Test
import kotlin.test.assertEquals

/** The words and colors a person sees for each chat event, notice and prompt. */
class ChatViewTest {
    private val alice = Profile("alice", NickColor.RED)
    private val name = Span("alice", TextColor.RED)
    private val fingerprint = Fingerprint("SHA256:atfHV/yeRd+dZg", short = "atfHV/ye")

    @Test
    fun `shows every event`() {
        assertEquals(StyledText(Span("Welcome, "), name, Span("! Type /help for commands.")), ChatView.show(ChatEvent.Welcome(alice)))
        assertEquals(StyledText(Span("* "), name, Span(" (atfHV/ye) joined")), ChatView.show(ChatEvent.Joined(alice, fingerprint)))
        assertEquals(StyledText(Span("* "), name, Span(" (atfHV/ye) left")), ChatView.show(ChatEvent.Left(alice, fingerprint)))
        assertEquals(StyledText(name, Span(": hi")), ChatView.show(ChatEvent.Said(alice, "hi")))
        assertEquals(StyledText(Span("* old (atfHV/ye) is now "), name), ChatView.show(ChatEvent.NickChanged("old", fingerprint, alice)))
    }

    @Test
    fun `shows every notice`() {
        fun text(notice: Notice) = ChatView.show(notice).map { it.plain }
        assertEquals(listOf("* /quit leave"), text(Notice.Help(listOf(HelpEntry("/quit", "leave")))))
        assertEquals(listOf("* usage: /nick <name>"), text(Notice.Usage("/nick <name>")))
        assertEquals(listOf("* unknown command /foo, try /help"), text(Notice.UnknownCommand("/foo")))
        assertEquals(listOf("* unknown color — try: red, blue"), text(Notice.UnknownColor(listOf("red", "blue"))))
        assertEquals(listOf(TOO_MANY_MESSAGES_NOTICE), text(Notice.TooManyMessages))
        assertEquals(listOf(FLOODING_NOTICE), text(Notice.Flooding))
        assertEquals(listOf(INPUT_OVERFLOW_NOTICE), text(Notice.InputOverflow))
        assertEquals(listOf(SHUTDOWN_NOTICE), text(Notice.ShuttingDown))
    }

    @Test
    fun `shows the answers to a join and to a wish`() {
        fun text(event: ChatEvent) = ChatView.show(event).plain
        val rules = NickRules(maxLength = 7, reservedFirst = '#')
        val rule = "only visible characters, at most 7, no space at either end and no # at the start"
        assertEquals(
            "* this name is not allowed ($rule), please connect with another one",
            text(ChatEvent.JoinRefused(JoinRefusal.NickNotAllowed(rules))),
        )
        assertEquals("* name 'alice' is taken, please connect with another one", text(ChatEvent.JoinRefused(JoinRefusal.NickTaken("alice"))))
        assertEquals(ALREADY_LOGGED_IN_NOTICE, text(ChatEvent.JoinRefused(JoinRefusal.AlreadyIn)))
        assertEquals("* name 'bob' is taken", text(ChatEvent.NickRefused("alice", "bob", NickRefusal.Taken)))
        assertEquals("* this name is not allowed ($rule)", text(ChatEvent.NickRefused("alice", "x", NickRefusal.NotAllowed(rules))))
        assertEquals("* you are already alice", text(ChatEvent.NickRefused("alice", "alice", NickRefusal.Unchanged)))
        assertEquals("* color set to red", text(ChatEvent.ColorChanged(Profile("alice", NickColor.RED))))
    }

    @Test
    fun `help is shown in two aligned columns`() {
        // The longest comes last, so that every entry has to count for the width.
        val entries = listOf(HelpEntry("/quit", "leave"), HelpEntry("/nick <name>", "change your name"))
        assertEquals(
            listOf("* /quit        leave", "* /nick <name> change your name"),
            ChatView.show(Notice.Help(entries)).map { it.plain },
        )
    }

    @Test
    fun `the prompt is the colored nick and a colon`() {
        assertEquals(StyledText(name, Span(": ")), ChatView.prompt(alice))
    }

    @Test
    fun `every nick color has a color of its own on the terminal`() {
        val colors = NickColor.entries.map { ChatView.prompt(Profile("x", it)).spans.first().color }
        assertEquals(colors.size, colors.toSet().size)
    }
}
