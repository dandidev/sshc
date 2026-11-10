package io.github.dandidev.sshc.chat

import kotlin.test.Test
import kotlin.test.assertEquals

/** How input lines become the chat's commands. */
class CommandParserTest {
    @Test
    fun `plain text is chat`() = assertEquals(Command.Say("hello /nick"), CommandParser.parse("hello /nick"))

    @Test
    fun `double slash sends literal slash`() = assertEquals(Command.Say("/etc/passwd"), CommandParser.parse("//etc/passwd"))

    @Test
    fun `unknown commands do not become chat`() {
        assertEquals(Command.Unknown("/foo"), CommandParser.parse("/foo secret"))
        assertEquals(Command.Unknown("/quitter"), CommandParser.parse("/quitter"))
        assertEquals(Command.Unknown("/"), CommandParser.parse("/"))
    }

    @Test
    fun `commands without argument ask for usage`() {
        assertEquals(Command.Usage("/nick <name>"), CommandParser.parse("/nick"))
        assertEquals(Command.Usage("/color <name>"), CommandParser.parse("/color   "))
    }

    @Test
    fun `parses commands`() {
        assertEquals(Command.Nick("Őry Béla"), CommandParser.parse("/nick   Őry Béla "))
        assertEquals(Command.Color("red"), CommandParser.parse("/color red"))
        assertEquals(Command.Quit, CommandParser.parse("/quit"))
        assertEquals(Command.Help, CommandParser.parse("/help"))
    }

}
