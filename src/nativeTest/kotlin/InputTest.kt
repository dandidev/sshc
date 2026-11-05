package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals

/** How input lines become commands, and which keystrokes count as text. */
class InputTest {
    @Test
    fun plainTextIsChat() = assertEquals(ParsedLine.Say("hello /nick"), parseLine("hello /nick"))

    @Test
    fun doubleSlashSendsLiteralSlash() = assertEquals(ParsedLine.Say("/etc/passwd"), parseLine("//etc/passwd"))

    @Test
    fun unknownCommandsDoNotBecomeChat() {
        assertEquals(ParsedLine.Unknown("/foo"), parseLine("/foo secret"))
        assertEquals(ParsedLine.Unknown("/quitter"), parseLine("/quitter"))
        assertEquals(ParsedLine.Unknown("/"), parseLine("/"))
    }

    @Test
    fun commandsWithoutArgumentAskForUsage() {
        assertEquals(ParsedLine.Usage("/nick <name>"), parseLine("/nick"))
        assertEquals(ParsedLine.Usage("/color <name>"), parseLine("/color   "))
    }

    @Test
    fun parsesCommands() {
        assertEquals(ParsedLine.Nick("Őry Béla"), parseLine("/nick   Őry Béla "))
        assertEquals(ParsedLine.Color("red"), parseLine("/color red"))
        assertEquals(ParsedLine.Quit, parseLine("/quit"))
        assertEquals(ParsedLine.Help, parseLine("/help"))
    }

    private fun filter(input: String, f: EscapeFilter = EscapeFilter()) = input.filter(f::isTextAfter)

    @Test
    fun dropsArrowAndFunctionKeys() {
        assertEquals("hello", filter("\u001b[Ahe\u001b[1;5Cll\u001bOPo"))
        assertEquals("x", filter("\u001b[200~x"))
    }

    @Test
    fun dropsAltKey() = assertEquals("b", filter("\u001bab"))

    @Test
    fun sequenceCanSpanTwoReads() {
        val f = EscapeFilter()
        assertEquals("a", filter("a\u001b[", f))
        assertEquals("b", filter("Ab", f))
    }

    @Test
    fun controlCharsEndASequence() {
        assertEquals("\r", filter("\u001b\r"))
        assertEquals("\u0003x", filter("\u001b[12\u0003x"))
    }
}
