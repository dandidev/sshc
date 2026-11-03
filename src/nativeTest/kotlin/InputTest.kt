package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals

/** How input lines become commands, and which keystrokes count as text. */
class InputTest {
    @Test
    fun plainTextIsChat() = assertEquals(Input.Say("hello /nick"), parseLine("hello /nick"))

    @Test
    fun doubleSlashSendsLiteralSlash() = assertEquals(Input.Say("/etc/passwd"), parseLine("//etc/passwd"))

    @Test
    fun unknownCommandsDoNotBecomeChat() {
        assertEquals(Input.Unknown("/foo"), parseLine("/foo secret"))
        assertEquals(Input.Unknown("/quitter"), parseLine("/quitter"))
        assertEquals(Input.Unknown("/"), parseLine("/"))
    }

    @Test
    fun commandsWithoutArgumentAskForUsage() {
        assertEquals(Input.Usage("/nick <name>"), parseLine("/nick"))
        assertEquals(Input.Usage("/color <name>"), parseLine("/color   "))
    }

    @Test
    fun parsesCommands() {
        assertEquals(Input.Nick("Őry Béla"), parseLine("/nick   Őry Béla "))
        assertEquals(Input.Color("red"), parseLine("/color red"))
        assertEquals(Input.Quit, parseLine("/quit"))
        assertEquals(Input.Help, parseLine("/help"))
    }

    private fun filter(input: String, f: EscapeFilter = EscapeFilter()) = input.filter(f::accept)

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
