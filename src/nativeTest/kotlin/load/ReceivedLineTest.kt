package io.github.dandidev.sshc.load

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private const val CLEAR_LINE = "\r\u001b[K"
private const val RED = "\u001b[31m"
private const val RESET = "\u001b[0m"

class ReceivedLineTest {
    @Test
    fun `the notice that the user is in a private room names the other person`() {
        assertEquals("bot-3", enteredPrivateRoomWithOrNull("* you are in @${RED}bot-3$RESET\r"))
        assertEquals("bot-3", enteredPrivateRoomWithOrNull("@${RED}bot-5$RESET ${RED}bot-4$RESET: * you are in @bot-3\r"), "behind the prompt")
        assertEquals(null, enteredPrivateRoomWithOrNull("* you are in #main\r"))
        assertEquals(null, enteredPrivateRoomWithOrNull("bot-3: * you are in @bot-4 said\r"))
    }

    @Test
    fun `a message is found behind the prompt it cleared and the colors of the nick`() {
        val line = "${RED}bot-3$RESET: $CLEAR_LINE${RED}bot-7$RESET: Ég a napmelegtől a kopár szík sarja,\r"
        assertEquals(SpokenLine("bot-7", "Ég a napmelegtől a kopár szík sarja,"), spokenLineOrNull(line))
    }

    @Test
    fun `a colon in the text stays in the text`() {
        assertEquals(SpokenLine("bot-1", "Azt hinné az ember: élő tilalomfa,"), spokenLineOrNull("bot-1: Azt hinné az ember: élő tilalomfa,\r"))
    }

    @Test
    fun `notices and the welcome and an empty prompt are no messages`() {
        assertNull(spokenLineOrNull("$CLEAR_LINE* ${RED}bot-2$RESET (abcd1234) joined\r"))
        assertNull(spokenLineOrNull("${CLEAR_LINE}Welcome, ${RED}bot-2$RESET! Type /help for commands.\r"))
        assertNull(spokenLineOrNull("${CLEAR_LINE}${RED}bot-2$RESET: "))
    }

    @Test
    fun `a private message is found behind the mark of its room and the colors`() {
        val line = "@${RED}bot-3$RESET ${RED}bot-3$RESET: Ég a napmelegtől a kopár szík sarja,\r"
        assertEquals(SpokenLine("bot-3", "Ég a napmelegtől a kopár szík sarja,", isPrivate = true), spokenLineOrNull(line))
    }

    @Test
    fun `a line of the main room is not private`() {
        assertEquals(false, spokenLineOrNull("bot-1: hi\r")?.isPrivate)
    }

    @Test
    fun `what a private room shows besides messages is no message`() {
        assertNull(spokenLineOrNull("@${RED}bot-3$RESET ${RED}bot-2$RESET: "), "the prompt of the room")
        assertNull(spokenLineOrNull("* @${RED}bot-3$RESET wrote to you\r"), "the notice of a message")
        assertNull(spokenLineOrNull("* you are in @${RED}bot-3$RESET\r"), "the notice of going in")
        assertNull(spokenLineOrNull("@bot-3"), "a mark and nothing more")
    }

    @Test
    fun `the notice that a message was refused is recognised behind the prompt`() {
        val notice = "* too many messages, this one was not sent"
        assertEquals(true, isRefusalNotice("${RED}bot-4$RESET: $notice\r"))
        assertEquals(true, isRefusalNotice("${CLEAR_LINE}@${RED}bot-3$RESET ${RED}bot-4$RESET: $notice\r"), "in a private room")
        assertEquals(true, isRefusalNotice(notice))
    }

    @Test
    fun `other lines are not the refusal notice`() {
        assertEquals(false, isRefusalNotice("bot-1: too many messages, this one was not sent\r"), "a message, not a notice")
        assertEquals(false, isRefusalNotice("* ${RED}bot-2$RESET (abcd1234) joined\r"))
        assertEquals(false, isRefusalNotice("bot-1: hi\r"))
    }

    @Test
    fun `the welcome tells the nick the server gave`() {
        assertEquals("bot-3-2", welcomedNickOrNull("${CLEAR_LINE}Welcome, ${RED}bot-3-2$RESET! Type /help for commands.\r"))
        assertNull(welcomedNickOrNull("${CLEAR_LINE}${RED}bot-2$RESET: Welcome, friends! Type /help for commands."))
    }

    @Test
    fun `the notice of a private message tells who wrote and may stand behind the prompt`() {
        assertEquals("bot-3", noteWriterOrNull("* @${RED}bot-3$RESET wrote to you\r"))
        assertEquals("bot-3", noteWriterOrNull("${RED}bot-4$RESET: * @${RED}bot-3$RESET wrote to you\r"), "behind the prompt")
        assertEquals("bot-3", noteWriterOrNull("@${RED}bot-5$RESET ${RED}bot-4$RESET: * @${RED}bot-3$RESET wrote to you"), "in a room")
    }

    @Test
    fun `other lines are not the notice of a private message`() {
        assertNull(noteWriterOrNull("bot-1: @bot-3 wrote to you\r"), "a message that says so")
        assertNull(noteWriterOrNull("* you are in @bot-3\r"))
        assertNull(noteWriterOrNull("* ${RED}bot-2$RESET (abcd1234) joined\r"))
    }

    @Test
    fun `the notice of being back in main is recognised and may stand behind the prompt`() {
        assertEquals(true, isBackInMainNotice("* you are in #main\r"))
        assertEquals(true, isBackInMainNotice("@${RED}bot-5$RESET ${RED}bot-4$RESET: * you are in #main\r"))
        assertEquals(false, isBackInMainNotice("* you are in @${RED}bot-3$RESET\r"), "a private room")
        assertEquals(false, isBackInMainNotice("bot-1: you are in #main\r"), "a message")
    }
}
