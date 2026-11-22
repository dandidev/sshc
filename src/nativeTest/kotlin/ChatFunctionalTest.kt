package io.github.dandidev.sshc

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
class ChatFunctionalTest {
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
    fun `the prompt shows the new nick after a rename`() = twoUsers { _, alice, _ ->
        alice.awaitPrompt("alice")
        alice.send("/nick carol\r")
        alice.awaitPrompt("carol")
        alice.await("is now")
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
    fun `a taken nick gets a suffix on join`() = twoUsers { server, _, bob ->
        val second = server.connect("BOB", source = "127.0.0.3")
        second.await("BOB-2")
        bob.await("BOB-2")
    }

    @Test
    fun `a nick with an invisible character is not another nick that looks the same`() = twoUsers { server, _, bob ->
        val second = server.connect("BOB\u200B", source = "127.0.0.3")
        val seen = second.await("BOB-2")
        assertFalse("\u200B" in seen, "the invisible character reached the screen: $seen")
        bob.await("BOB-2")
    }

    @Test
    fun `a nick cannot pass for a server notice behind an invisible character`() = twoUsers { server, _, bob ->
        server.connect("\u200B* admin left", source = "127.0.0.3").await("Welcome")
        val seen = bob.await("admin left")
        assertFalse("\u200B" in seen, "the invisible character reached the screen: $seen")
        assertFalse("* admin left" in seen, "it passes for a notice: $seen")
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

    @Test
    fun `a private message brings only its recipient a notice and nobody its text`() = twoUsers { server, alice, bob ->
        val carol = server.connect("carol", source = "127.0.0.3")
        carol.await("Welcome")
        bob.await("joined")
        alice.await("joined")
        alice.send("@bob titok\r")
        assertFalse("titok" in bob.await("wrote to you"))
        alice.send("/go #main\rmarker\r")
        val carolSaw = carol.await("marker")
        assertFalse("titok" in carolSaw || "wrote to you" in carolSaw, carolSaw)
    }

    @Test
    fun `a private message to someone not logged in tells only the sender`() = twoUsers { _, alice, bob ->
        alice.send("/msg carol hi\r")
        alice.await("carol is not here")
        alice.send("marker\r")
        assertFalse("not here" in bob.await("marker"))
    }

    @Test
    fun `going to a private room shows its messages and the prompt and going back returns to the main room`() = twoUsers { _, alice, bob ->
        alice.send("@bob titok\r")
        alice.await("you are in")
        bob.await("wrote to you")
        bob.send("/go @alice\r")
        val seen = bob.await("titok")
        assertTrue("you are in" in seen && "@alice bob: " in plain(seen), seen)
        bob.send("/go #main\r")
        assertTrue("you are in #main" in bob.await("you are in #main"))
    }

    @Test
    fun `a line in a private room reaches only the other who sees it as a message`() = twoUsers { server, alice, bob ->
        val carol = server.connect("carol", source = "127.0.0.3")
        carol.await("Welcome")
        bob.await("joined")
        alice.await("joined")
        alice.send("@bob szia\r")
        bob.await("wrote to you")
        bob.send("/go @alice\r")
        alice.send("/go @bob\r")
        alice.await("you are in")
        bob.await("you are in")
        alice.send("ketten\r")
        val bobSaw = bob.await("ketten")
        assertFalse("wrote to you" in bobSaw, bobSaw)
        bob.send("/go #main\r")
        val carolSaw = carol.await("joined")
        assertFalse("ketten" in carolSaw, carolSaw)
    }

    // The text without its colors.
    private fun plain(text: String) = text.replace(Regex("\u001b\\[[0-9;]*m"), "")

    @Test
    fun `a private line starts with the other person on each screen as the prompt does`() = twoUsers { _, alice, bob ->
        alice.send("@bob szia\r")
        bob.await("wrote to you")
        bob.send("/go @alice\r")
        val bobSaw = plain(bob.await("szia"))
        assertTrue("@alice alice: szia" in bobSaw, bobSaw)
        bob.send("hello\r")
        val aliceSaw = plain(alice.await("hello"))
        assertTrue("@bob bob: hello" in aliceSaw, aliceSaw)
    }

    @Test
    fun `leaving a private room tells the other and a message from the other opens it again`() = twoUsers { _, alice, bob ->
        alice.send("@bob first\r")
        bob.await("wrote to you")
        alice.send("/leave @bob\r")
        alice.await("you left the conversation with")
        bob.await("left the conversation")
        bob.send("@alice back\r")
        alice.await("wrote to you")
    }

    @Test
    fun `deleting a private room tells the other and the room is gone`() = twoUsers { _, alice, bob ->
        alice.send("@bob secret\r")
        bob.await("wrote to you")
        alice.send("/delete @bob\r")
        alice.await("you deleted the conversation with")
        bob.await("deleted the conversation")
        bob.send("/go @alice\r")
        bob.await("no conversation with alice")
    }

    @Test
    fun `rooms lists the main room and the private rooms of the user`() = twoUsers { _, alice, bob ->
        alice.send("@bob hi\r")
        bob.await("wrote to you")
        alice.send("/rooms\r")
        val aliceSaw = alice.await("(here)")
        assertTrue("rooms: #main, @" in aliceSaw && "#main (here)" !in aliceSaw, aliceSaw)
        bob.send("/rooms\r")
        bob.await("rooms: #main (here)")
        bob.await("alice")
    }

    @Test
    fun `when the other quits the private room closes and the user in it is back in the main room`() = twoUsers { _, alice, bob ->
        alice.send("@bob hi\r")
        bob.await("wrote to you")
        alice.send("/go @bob\r")
        alice.await("you are in")
        bob.send("/quit\r")
        alice.await("so the conversation is closed")
        alice.await("you are in #main")
    }
}
