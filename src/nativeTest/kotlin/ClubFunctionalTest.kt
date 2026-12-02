package io.github.dandidev.sshc

import io.github.dandidev.sshc.protection.MESSAGE_BURST
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// How a prompt ends: the color reset after the nick, then the separator.
private const val PROMPT_END = "\u001b[0m: "

// Around an incoming line: save the cursor, insert a line above the typed one, and later go back down to it.
private const val INSERT_LINE_ABOVE = "\u001b7\r\u001b[1L"
private const val BACK_TO_TYPED_LINE = "\u001b8\u001b[1B"
private const val CLEAR_TO_END = "\u001b[K"

/** What users see of each other through real SSH connections. */
class ClubFunctionalTest {
    private fun twoUsers(test: (TestServer, TestClient, TestClient) -> Unit) = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val alice = server.connect("alice")
        alice.await("Welcome")
        bob.await("joined")
        test(server, alice, bob)
    }

    // Each wait consumes what it read, so a match can only be a prompt that wasn't seen yet.
    private fun TestClient.awaitPrompt(nick: String) {
        val seen = await(PROMPT_END)
        assertTrue(seen.endsWith("$nick$PROMPT_END"), seen)
    }

    @Test
    fun `the prompt follows the welcome and every Enter`() = withServer { server ->
        val alice = server.connect("alice")
        alice.await("Welcome")
        alice.awaitPrompt("alice")
        alice.send("hello\r")
        alice.awaitPrompt("alice")
        alice.send("\r")
        alice.awaitPrompt("alice")
    }

    @Test
    fun `an incoming message goes above the line being typed and leaves it alone`() = twoUsers { _, alice, bob ->
        alice.send("hello\r")
        val seen = bob.await("hello")
        assertTrue(INSERT_LINE_ABOVE in seen && seen.endsWith("alice$PROMPT_END" + "hello"), seen)
        assertFalse(CLEAR_TO_END in seen, seen)
        bob.await(BACK_TO_TYPED_LINE)
    }

    @Test
    fun `a long message is wrapped to the width the receiver set`() = twoUsers { _, alice, bob ->
        bob.send("/width 20\r")
        bob.await("width set to 20")
        alice.send("hello there my friend, how are you\r")
        val seen = bob.await("you")
        assertTrue("\u001b7\r\u001b[3L" in seen, seen)
    }

    @Test
    fun `a width that is not a column count is refused with its usage and the width stays`() = twoUsers { _, alice, bob ->
        bob.send("/width 20\r")
        bob.await("width set to 20")
        for (bad in listOf("0", "abc", "10001")) {
            bob.send("/width $bad\r")
            bob.await("usage: /width\r\n[columns]") // a reply too is wrapped at the width that stays
        }
        alice.send("hello there my friend, how are you\r")
        val seen = bob.await("you")
        assertTrue("\u001b7\r\u001b[3L" in seen, seen)
    }

    @Test
    fun `asking the terminal sets the width from its answer`() = twoUsers { _, _, bob ->
        bob.send("/width\r")
        bob.await("\u001b[6n")
        bob.send("\u001b[30;77R\r")
        bob.await("width set to 77")
    }

    @Test
    fun `with rlwrap on an incoming message replaces the line and the prompt follows`() = twoUsers { _, alice, bob ->
        bob.send("/rlwrap on\r")
        bob.await("rlwrap on")
        bob.awaitPrompt("bob")
        alice.send("hello\r")
        val seen = bob.await("hello")
        assertTrue(CLEAR_TO_END in seen, seen)
        assertFalse(INSERT_LINE_ABOVE in seen, seen)
        bob.awaitPrompt("bob")
    }

    @Test
    fun `with rlwrap off again an incoming message goes above the typed line`() = twoUsers { _, alice, bob ->
        bob.send("/rlwrap on\r")
        bob.await("rlwrap on")
        bob.send("/rlwrap off\r")
        bob.await("rlwrap off")
        bob.awaitPrompt("bob")
        alice.send("hello\r")
        val seen = bob.await("hello")
        assertTrue(INSERT_LINE_ABOVE in seen, seen)
    }

    @Test
    fun `the prompt shows the new nick after a rename`() = twoUsers { _, alice, _ ->
        alice.awaitPrompt("alice")
        alice.send("/nick carol\r")
        alice.await("is now") // told before the prompt, which already shows the new nick
        alice.awaitPrompt("carol")
    }

    @Test
    fun `join is announced with the fingerprint`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        server.connect("alice")
        val announcement = bob.await("joined")
        assertTrue(Regex("""alice\S* \(\S{8}\) joined""").containsMatchIn(announcement), announcement)
    }

    @Test
    fun `message arrives intact`() = twoUsers { _, alice, bob ->
        alice.send("szia árvíztűrő 中 😀\r")
        assertTrue("szia árvíztűrő 中 😀" in bob.await("😀"))
    }

    @Test
    fun `character split across writes arrives whole`() = twoUsers { _, alice, bob ->
        val bytes = "á\r".encodeToByteArray()
        alice.sendBytes(bytes.copyOfRange(0, 1))
        alice.sendBytes(bytes.copyOfRange(1, bytes.size))
        bob.await("á")
    }

    @Test
    fun `arrow keys leave no trace`() = twoUsers { _, alice, bob ->
        alice.send("\u001b[Aarrow\r")
        assertFalse("[A" in bob.await("arrow"))
    }

    @Test
    fun `commands stay private`() = twoUsers { _, alice, bob ->
        alice.send("/foo secret\r/nick\r/color\r/help\r")
        alice.await("unknown command /foo")
        alice.await("usage: /nick")
        alice.await("usage: /color")
        alice.send("marker\r")
        assertFalse("secret" in bob.await("marker"))
    }

    @Test
    fun `double slash sends a literal slash`() = twoUsers { _, alice, bob ->
        alice.send("//etc/passwd\r")
        bob.await(": /etc/passwd")
    }

    @Test
    fun `a taken nick is refused`() = twoUsers { _, alice, _ ->
        alice.send("/nick BOB\r")
        alice.await("name 'BOB' is taken")
    }

    @Test
    fun `a nick change to one's own nick is answered and nobody else hears of it`() = twoUsers { _, alice, bob ->
        alice.send("/nick alice\r")
        alice.await("* you are already alice")
        alice.send("marker\r")
        val seen = bob.await("marker")
        assertFalse("is now" in seen || "already" in seen, "the room heard of it: $seen")
    }

    @Test
    fun `a person who joins is shown the last messages of the room after the welcome`() = twoUsers { server, alice, bob ->
        alice.send("before\r")
        bob.await("before")
        val carol = server.connect("carol", source = "127.0.0.3")
        val seen = carol.await("before")
        assertTrue(seen.indexOf("Welcome") in 0..<seen.indexOf("before"), seen)
    }

    @Test
    fun `a taken nick is refused on login and the others hear nothing of it`() = twoUsers { server, alice, bob ->
        val second = server.connect("BOB", source = "127.0.0.3")
        second.await("name 'BOB' is taken, please connect with another one")
        val log = server.awaitLog(": nick taken")
        assertTrue(Regex("\\S+ SHA256:\\S+ - join refused, username 'BOB': nick taken").containsMatchIn(log), log)
        bob.send("marker\r")
        val seen = alice.await("marker")
        assertFalse("joined" in seen || "BOB-2" in seen, seen)
    }

    @Test
    fun `a name with an invisible character is refused with the rule so it can't look like another nick`() = twoUsers { server, _, _ ->
        val second = server.connect("BOB\u200B", source = "127.0.0.3")
        val seen = second.await("no * at the start), please connect with another one")
        assertFalse("\u200B" in seen, "the invisible character reached the screen: $seen")
    }

    @Test
    fun `a name that would pass for a server notice behind an invisible character is refused and reaches nobody`() = twoUsers { server, _, bob ->
        server.connect("\u200B* admin left", source = "127.0.0.3").await("this name is not allowed")
        // Carol comes after the refusal, so seeing her shows what the refusal led to.
        server.connect("carol", source = "127.0.0.4").await("Welcome")
        val seen = bob.await("carol")
        assertFalse("admin left" in seen, "the refused name reached the room: $seen")
    }

    @Test
    fun `a nick change to a name with an invisible character is refused with the rule and nobody else hears of it`() = twoUsers { server, alice, bob ->
        alice.send("/nick ali\u200Bce\r")
        alice.await("no * at the start)")
        val log = server.awaitLog("not changed to 'ali\\xe2\\x80\\x8bce': nick not allowed")
        assertTrue(Regex("SHA256:\\S+ 'alice' nick not changed").containsMatchIn(log), log)
        alice.send("still alice\r")
        val seen = bob.await("still alice")
        assertFalse("is now" in seen, "the room heard of a change: $seen")
    }

    @Test
    fun `rename and color work`() = twoUsers { _, alice, bob ->
        alice.send("/nick carol\r")
        bob.await("is now")
        alice.send("/color red\r")
        alice.await("color set to red")
        alice.send("hi\r")
        assertTrue("carol" in bob.await("hi"))
    }

    @Test
    fun `message flood is limited and the sender is told`() = twoUsers { server, alice, bob ->
        val carol = server.connect("carol", source = "127.0.0.3")
        carol.await("Welcome")
        bob.await("joined")
        alice.send((1..20).joinToString("") { "flood$it\r" })
        alice.await("too many messages")
        carol.send("marker\r")
        assertEquals(MESSAGE_BURST, Regex("flood").findAll(bob.await("marker")).count())
    }
}
