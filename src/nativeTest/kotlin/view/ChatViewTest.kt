package io.github.dandidev.sshc.view

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Fingerprint
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.terminal.Placement
import io.github.dandidev.sshc.terminal.Span
import io.github.dandidev.sshc.terminal.StyledText
import io.github.dandidev.sshc.terminal.TextColor
import kotlin.test.Test
import kotlin.test.assertEquals

/** The words and colors a person sees for each chat event, notice and prompt. */
class ChatViewTest {
    private val alice = Profile("alice", NickColor.RED)
    private val name = Span("alice", TextColor.RED)
    private val fingerprint = Fingerprint("SHA256:atfHV/yeRd+dZg")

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
        assertEquals(listOf("* /quit  leave"), text(Notice.Help(listOf("* /quit  leave"))))
        assertEquals(listOf("* usage: /nick <name>"), text(Notice.Usage("/nick <name>")))
        assertEquals(listOf("* unknown command /foo, try /help"), text(Notice.UnknownCommand("/foo")))
        assertEquals(listOf("* unknown color — try: red, blue"), text(Notice.UnknownColor(listOf("red", "blue"))))
        assertEquals(listOf(TOO_MANY_MESSAGES_NOTICE), text(Notice.TooManyMessages))
        assertEquals(listOf(FLOODING_NOTICE), text(Notice.Flooding))
        assertEquals(listOf(INPUT_OVERFLOW_NOTICE), text(Notice.InputOverflow))
        assertEquals(listOf(NICK_NOT_ALLOWED_NOTICE), text(Notice.NickNotAllowed))
        assertEquals(listOf(SHUTDOWN_NOTICE), text(Notice.ShuttingDown))
        assertEquals(listOf("* name 'alice' is taken, please connect with another one"), text(Notice.NickTaken("alice")))
        assertEquals(listOf("* name 'bob' is taken"), text(Notice.NickChangeTaken("bob")))
        assertEquals(listOf(NICK_CHANGE_NOT_ALLOWED_NOTICE), text(Notice.NickChangeNotAllowed))
        assertEquals(listOf("* you are already alice"), text(Notice.NickUnchanged("alice")))
        assertEquals(listOf("* color set to red"), text(Notice.ColorChanged(NickColor.RED)))
        assertEquals(listOf(ALREADY_LOGGED_IN_NOTICE), text(Notice.AlreadyLoggedIn))
    }

    @Test
    fun `only the closing notices end the output and the rest reply`() {
        val closing = setOf<Notice>(Notice.ShuttingDown)
        val all = listOf(Notice.Help(listOf("x")), Notice.Usage("x"), Notice.UnknownCommand("x"), Notice.UnknownColor(listOf("x")), Notice.TooManyMessages,
            Notice.Flooding, Notice.InputOverflow, Notice.NickNotAllowed, Notice.NickTaken("x"), Notice.NickChangeTaken("x"), Notice.NickChangeNotAllowed,
            Notice.NickUnchanged("x"), Notice.ColorChanged(NickColor.RED), Notice.AlreadyLoggedIn, Notice.ShuttingDown)
        for (notice in all) {
            assertEquals(if (notice in closing) Placement.Last else Placement.Reply, notice.placement, notice.toString())
        }
    }

    @Test
    fun `the prompt is the colored nick and a colon`() {
        assertEquals(StyledText(name, Span(": ")), ChatView.show(Prompt(alice)))
    }

    @Test
    fun `every nick color has a color of its own on the terminal`() {
        val colors = NickColor.entries.map { ChatView.show(Prompt(Profile("x", it))).spans.first().color }
        assertEquals(colors.size, colors.toSet().size)
    }
}
