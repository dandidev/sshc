package io.github.dandidev.sshc.chat.internal

import kotlin.test.Test
import kotlin.test.assertEquals

/** How input lines become the chat's commands. */
class InputTest {
    @Test
    fun `plain text is chat`() = assertEquals(ParsedLine.Say("hello /nick"), parseLine("hello /nick"))

    @Test
    fun `double slash sends literal slash`() = assertEquals(ParsedLine.Say("/etc/passwd"), parseLine("//etc/passwd"))

    @Test
    fun `unknown commands do not become chat`() {
        assertEquals(ParsedLine.Unknown("/foo"), parseLine("/foo secret"))
        assertEquals(ParsedLine.Unknown("/quitter"), parseLine("/quitter"))
        assertEquals(ParsedLine.Unknown("/"), parseLine("/"))
    }

    @Test
    fun `commands without argument ask for usage`() {
        assertEquals(ParsedLine.Usage("/nick <name>"), parseLine("/nick"))
        assertEquals(ParsedLine.Usage("/color <name>"), parseLine("/color   "))
    }

    @Test
    fun `parses commands`() {
        assertEquals(ParsedLine.Nick("Őry Béla"), parseLine("/nick   Őry Béla "))
        assertEquals(ParsedLine.Color("red"), parseLine("/color red"))
        assertEquals(ParsedLine.Quit, parseLine("/quit"))
        assertEquals(ParsedLine.Help, parseLine("/help"))
    }

}
