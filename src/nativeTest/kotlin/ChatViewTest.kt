package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.ChatEvent
import io.github.dandidev.sshc.chat.Conversation
import io.github.dandidev.sshc.chat.CurrentRoom
import io.github.dandidev.sshc.chat.NickColor
import io.github.dandidev.sshc.chat.Profile
import io.github.dandidev.sshc.chat.RoomId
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
    private val fingerprint = "SHA256:atfHV/yeRd+dZg"

    @Test
    fun `shows every event`() {
        assertEquals(StyledText(Span("Welcome, "), name, Span("! Type /help for commands.")), ChatView.show(ChatEvent.Welcome(alice)))
        assertEquals(StyledText(Span("* "), name, Span(" (atfHV/ye) joined")), ChatView.show(ChatEvent.Joined(alice, fingerprint)))
        assertEquals(StyledText(Span("* "), name, Span(" (atfHV/ye) left")), ChatView.show(ChatEvent.Left(alice, fingerprint)))
        assertEquals(StyledText(name, Span(": hi")), ChatView.show(ChatEvent.Said(alice, "hi")))
        val bob = Profile("bob", NickColor.RED)
        assertEquals(
            StyledText(Span("@"), Span("bob", TextColor.RED), Span(" "), name, Span(": psst")),
            ChatView.show(ChatEvent.Said(alice, "psst", partner = bob)),
        )
        assertEquals(StyledText(Span("* old (atfHV/ye) is now "), name), ChatView.show(ChatEvent.Renamed("old", fingerprint, alice)))
        assertEquals(StyledText(Span("* name 'bob' is taken")), ChatView.show(ChatEvent.NickTaken("bob")))
        assertEquals(StyledText(Span("* unknown color — try: red, blue")), ChatView.show(ChatEvent.UnknownColor(listOf("red", "blue"))))
        assertEquals(StyledText(Span("* color set to red")), ChatView.show(ChatEvent.ColorSet("red")))
        assertEquals(StyledText(Span("* @"), name, Span(" wrote to you")), ChatView.show(ChatEvent.PrivateNotice(alice, fingerprint)))
        assertEquals(StyledText(Span("* bob is not here")), ChatView.show(ChatEvent.NotHere("bob")))
        assertEquals(StyledText(Span("* no conversation with bob")), ChatView.show(ChatEvent.NoConversation("bob")))
        assertEquals(StyledText(Span("* too many conversations, leave or delete one first")), ChatView.show(ChatEvent.TooManyConversations))
        val rooms = ChatEvent.Rooms(
            isMainCurrent = false,
            conversations = listOf(Conversation(alice, isCurrent = true), Conversation(Profile("bob", NickColor.RED), isCurrent = false)),
        )
        assertEquals(
            StyledText(Span("* rooms: #main"), Span(", @"), name, Span(" (here)"), Span(", @"), Span("bob", TextColor.RED)),
            ChatView.show(rooms),
        )
        assertEquals(StyledText(Span("* rooms: #main (here)")), ChatView.show(ChatEvent.Rooms(isMainCurrent = true, conversations = emptyList())))
        assertEquals(StyledText(Span("* "), name, Span(" left the conversation")), ChatView.show(ChatEvent.ConversationLeft(alice)))
        assertEquals(StyledText(Span("* you left the conversation with "), name), ChatView.show(ChatEvent.YouLeftConversation(alice)))
        assertEquals(StyledText(Span("* "), name, Span(" deleted the conversation")), ChatView.show(ChatEvent.ConversationDeleted(alice)))
        assertEquals(StyledText(Span("* you deleted the conversation with "), name), ChatView.show(ChatEvent.YouDeletedConversation(alice)))
        assertEquals(StyledText(Span("* "), name, Span(" left the chat, so the conversation is closed")), ChatView.show(ChatEvent.ConversationClosed(alice)))
        assertEquals(StyledText(Span("* you are in "), Span("#main")), ChatView.show(ChatEvent.WentTo(CurrentRoom.Main)))
        val withAlice = CurrentRoom.Private(RoomId.between("SHA256:alice", "SHA256:bob"), alice)
        assertEquals(StyledText(Span("* you are in "), Span("@"), name), ChatView.show(ChatEvent.WentTo(withAlice)))
        assertEquals(StyledText(Span("* you can't write to yourself")), ChatView.show(ChatEvent.NotToYourself))
    }

    @Test
    fun `shows every notice`() {
        fun text(notice: Notice) = ChatView.show(notice).map { it.plain }
        assertEquals(HELP_LINES, text(Notice.Help))
        assertEquals(listOf("* usage: /nick <name>"), text(Notice.Usage("/nick <name>")))
        assertEquals(listOf("* unknown command /foo, try /help"), text(Notice.UnknownCommand("/foo")))
        assertEquals(listOf(TOO_MANY_MESSAGES), text(Notice.TooManyMessages))
        assertEquals(listOf(FLOODING_NOTICE), text(Notice.Flooding))
        assertEquals(listOf(INPUT_OVERFLOW_NOTICE), text(Notice.InputOverflow))
        assertEquals(listOf(INVALID_NAME_NOTICE), text(Notice.NameRefused))
        assertEquals(listOf(SHUTDOWN_NOTICE), text(Notice.ShuttingDown))
        assertEquals(listOf(LOGGED_IN_ELSEWHERE_NOTICE), text(Notice.LoggedInElsewhere))
    }

    @Test
    fun `only the closing notices end the output and the rest reply`() {
        val closing = setOf<Notice>(Notice.ShuttingDown, Notice.LoggedInElsewhere)
        val all = listOf(Notice.Help, Notice.Usage("x"), Notice.UnknownCommand("x"), Notice.TooManyMessages,
            Notice.Flooding, Notice.InputOverflow, Notice.NameRefused, Notice.ShuttingDown, Notice.LoggedInElsewhere)
        for (notice in all) {
            assertEquals(if (notice in closing) Placement.Last else Placement.Reply, notice.placement, notice.toString())
        }
    }

    @Test
    fun `the prompt is the colored nick and a colon in the main room`() {
        assertEquals(StyledText(name, Span(": ")), ChatView.show(Prompt(alice, CurrentRoom.Main)))
    }

    @Test
    fun `in a private room the prompt shows the other before the nick`() {
        val room = CurrentRoom.Private(RoomId.between("SHA256:alice", "SHA256:bob"), Profile("bob", NickColor.RED))
        assertEquals(StyledText(Span("@"), Span("bob", TextColor.RED), Span(" "), name, Span(": ")), ChatView.show(Prompt(alice, room)))
    }

    @Test
    fun `every nick color has a color of its own on the terminal`() {
        val colors = NickColor.entries.map { ChatView.show(Prompt(Profile("x", it), CurrentRoom.Main)).spans.first().color }
        assertEquals(colors.size, colors.toSet().size)
    }
}
