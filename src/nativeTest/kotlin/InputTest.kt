package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals

/** How input lines become commands, and which keystrokes count as text. */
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

    private fun filter(input: String, f: EscapeFilter = EscapeFilter()) = input.filter(f::tryPassChar)

    @Test
    fun `drops arrow and function keys`() {
        assertEquals("hello", filter("\u001b[Ahe\u001b[1;5Cll\u001bOPo"))
        assertEquals("x", filter("\u001b[200~x"))
    }

    @Test
    fun `drops alt key`() = assertEquals("b", filter("\u001bab"))

    @Test
    fun `sequence can span two reads`() {
        val f = EscapeFilter()
        assertEquals("a", filter("a\u001b[", f))
        assertEquals("b", filter("Ab", f))
    }

    @Test
    fun `control chars end aSequence`() {
        assertEquals("\r", filter("\u001b\r"))
        assertEquals("\u0003x", filter("\u001b[12\u0003x"))
    }
}
