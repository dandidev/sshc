package io.github.dandidev.sshc.load

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private const val CLEAR_LINE = "\r\u001b[K"
private const val RED = "\u001b[31m"
private const val RESET = "\u001b[0m"

class ReceivedLineTest {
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
    fun `the welcome tells the nick the server gave`() {
        assertEquals("bot-3-2", welcomedNickOrNull("${CLEAR_LINE}Welcome, ${RED}bot-3-2$RESET! Type /help for commands.\r"))
        assertNull(welcomedNickOrNull("${CLEAR_LINE}${RED}bot-2$RESET: Welcome, friends! Type /help for commands."))
    }
}
