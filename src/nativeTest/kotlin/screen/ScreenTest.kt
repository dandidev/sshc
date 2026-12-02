package io.github.dandidev.sshc.screen

import io.github.dandidev.sshc.TestProcess
import io.github.dandidev.sshc.TestServer
import io.github.dandidev.sshc.withServer
import kotlin.test.Test
import kotlin.test.assertEquals

private const val WELCOME_BOB = "Welcome, bob! Type /help for commands."
private const val FINGERPRINT_PREFIX = "SHA256:"
private const val SHORT_FINGERPRINT_LENGTH = 8
private const val PROMPT_COLUMN = 5 // after "bob: "

// Longer than a row: with "bob: " in front it takes 80 columns and 25 more.
private val LONG_TYPED = "x".repeat(60) + " " + "y".repeat(39)

/**
 * What a user sees in a real terminal while they type and messages arrive, in both output modes.
 *
 * The byte-level tests can't tell what a screen shows once a terminal, the client's line editing or
 * `rlwrap` have done their part, and that is where the faults of the typed line were. Each test plays
 * one situation with bob, who runs the mode under test, and alice, who sends from a plain `ssh -T`. It
 * checks bob's whole screen, or where his cursor is. A known limit is pinned down as exactly as the
 * rest, so that any change in what users see, for better or worse, shows up here.
 */
class ScreenTest {
    // ---- with rlwrap off: plain ssh -T, messages go above the typed line

    @Test
    fun `with rlwrap off a message to someone not typing comes above the prompt`() = conversation(ClientKind.PLAIN) { messageToIdle() }

    @Test
    fun `with rlwrap off the cursor stays after the prompt when a message comes`() = conversation(ClientKind.PLAIN) { cursorAfterMessageToIdle() }

    @Test
    fun `with rlwrap off a message comes above the line being typed`() = conversation(ClientKind.PLAIN) { messageWhileTyping() }

    @Test
    fun `with rlwrap off the cursor stays at the end of the typed text when a message comes`() = conversation(ClientKind.PLAIN) { cursorAfterMessageWhileTyping() }

    @Test
    fun `with rlwrap off typing goes on after a message`() = conversation(ClientKind.PLAIN) { typingGoesOn() }

    @Test
    fun `with rlwrap off several messages come in order above the typed line`() = conversation(ClientKind.PLAIN) { severalMessages() }

    @Test
    fun `with rlwrap off a long message is wrapped between words by the server`() = conversation(ClientKind.PLAIN) {
        alice.say(LONG_MESSAGE)
        bobSees(
            "alice: " + "aaaa ".repeat(14).trimEnd(),
            "aaaa ".repeat(6).trimEnd(),
            "bob:",
        )
    }

    @Test
    fun `with rlwrap off a message is wrapped to the width set with the width command`() = conversation(ClientKind.PLAIN) {
        bob.type("/width 40")
        bob.pressEnter()
        bobSees("bob: /width 40", "* width set to 40", "bob:")
        alice.say(LONG_MESSAGE)
        bobSees(
            "bob: /width 40", "* width set to 40",
            "alice: " + "aaaa ".repeat(6).trimEnd(),
            "aaaa ".repeat(8).trimEnd(),
            "aaaa ".repeat(6).trimEnd(),
            "bob:",
        )
    }

    @Test
    fun `with rlwrap off the answer to a color command comes under the sent line before the new prompt`() = conversation(ClientKind.PLAIN) {
        bob.say("/color purple")
        bobSees("bob: /color purple", "* unknown color — try: red, green, yellow, blue, magenta, cyan, orange, pink", "bob:")
        bob.say("/color Green")
        bobSees(
            "bob: /color purple", "* unknown color — try: red, green, yellow, blue, magenta, cyan, orange, pink",
            "bob: /color Green", "* color set to green", "bob:",
        )
    }

    @Test
    fun `with rlwrap off a refused nick is told with the rule under the sent line and the nick stays`() = conversation(ClientKind.PLAIN) {
        bob.say("/nick *bob")
        bobSees(
            "bob: /nick *bob",
            "* this name is not allowed (only visible characters, at most 24, no space at",
            "either end and no * at the start)",
            "bob:",
        )
    }

    @Test
    fun `with rlwrap off a wish for one's own nick is answered under the sent line`() = conversation(ClientKind.PLAIN) {
        bob.say("/nick bob")
        bobSees("bob: /nick bob", "* you are already bob", "bob:")
    }

    @Test
    fun `with rlwrap off a quit ends ssh with exit status 0`() = conversation(ClientKind.PLAIN) {
        bob.say("/quit")
        bob.awaitScreen("ssh to exit with status 0") { screen -> screen.rows.any { it == "exit 0" } }
    }

    @Test
    fun `a person who joins sees the last messages of the room under the welcome`() = withServer { server ->
        val tmux = Tmux()
        try {
            val alice = ScreenUser(tmux, server, "alice", ClientKind.PLAIN)
            val welcome = "Welcome, alice! Type /help for commands."
            alice.awaitScreen(TmuxScreen.of(welcome, "alice:"))
            alice.type("one")
            alice.pressEnter()
            alice.awaitScreen(TmuxScreen.of(welcome, "alice: one", "alice:"))
            alice.type("two")
            alice.pressEnter()
            alice.awaitScreen(TmuxScreen.of(welcome, "alice: one", "alice: two", "alice:"))
            val bob = ScreenUser(tmux, server, "bob", ClientKind.PLAIN)
            bob.awaitScreen(TmuxScreen.of(WELCOME_BOB, "alice: one", "alice: two", "bob:"))
        } finally {
            tmux.close()
        }
    }

    @Test
    fun `with rlwrap off the sent line stays and a message after it comes above the new prompt`() = conversation(ClientKind.PLAIN) { messageAfterSending() }

    @Test
    fun `with rlwrap off a conversation back and forth shows every line once and in order`() = conversation(ClientKind.PLAIN) { conversation() }

    @Test
    fun `with rlwrap off a message at the moment of Enter comes before or after the sent line`() = conversation(ClientKind.PLAIN) { messageAtEnter() }

    @Test
    fun `with rlwrap off Backspace after a message erases only the typed text`() = conversation(ClientKind.PLAIN) { backspaceAfterMessage() }

    @Test
    fun `with rlwrap off the cursor goes back to the prompt when Backspace erased the typed text`() = conversation(ClientKind.PLAIN) { cursorAfterBackspace() }

    @Test
    fun `with rlwrap off a message splits a typed line longer than a row`() = conversation(ClientKind.PLAIN) {
        typeLongLineAndReceive()
        bobSees(
            "bob: " + LONG_TYPED.take(75),
            "alice: hello",
            LONG_TYPED.drop(75),
        )
    }

    @Test
    fun `with rlwrap off Ctrl-R shows the split typed line again whole`() = conversation(ClientKind.PLAIN) {
        typeLongLineAndReceive()
        bob.pressCtrlR()
        bobSees(
            "bob: " + LONG_TYPED.take(75),
            "alice: hello",
            LONG_TYPED.drop(75) + "^R",
            LONG_TYPED.take(80),
            LONG_TYPED.drop(80),
        )
    }

    @Test
    fun `with rlwrap off a split typed line is still sent whole`() = conversation(ClientKind.PLAIN) { splitLineSentWhole() }

    @Test
    fun `with rlwrap off a message at the bottom of the screen scrolls the screen and keeps the typed line`() = conversation(ClientKind.PLAIN) { messageAtBottom() }

    @Test
    fun `with rlwrap off the cursor stays at the end of the typed text at the bottom of the screen`() = conversation(ClientKind.PLAIN) { cursorAtBottom() }

    @Test
    fun `with rlwrap off both users typing see the other's message above their own typed line`() = conversation(ClientKind.PLAIN) { bothTyping() }

    // ---- with rlwrap on: rlwrap -A ssh -T, the line is cleared, the messages and a new prompt follow

    @Test
    fun `with rlwrap on a message to someone not typing comes above the prompt`() = conversation(ClientKind.RLWRAP) { messageToIdle() }

    @Test
    fun `with rlwrap on the cursor stays after the prompt when a message comes`() = conversation(ClientKind.RLWRAP) { cursorAfterMessageToIdle() }

    @Test
    fun `with rlwrap on a message comes above the line being typed`() = conversation(ClientKind.RLWRAP) { messageWhileTyping() }

    @Test
    fun `with rlwrap on the cursor stays at the end of the typed text when a message comes`() = conversation(ClientKind.RLWRAP) { cursorAfterMessageWhileTyping() }

    @Test
    fun `with rlwrap on typing goes on after a message`() = conversation(ClientKind.RLWRAP) { typingGoesOn() }

    @Test
    fun `with rlwrap on several messages come in order above the typed line`() = conversation(ClientKind.RLWRAP) { severalMessages() }

    @Test
    fun `with rlwrap on a long message is wrapped by the terminal`() = conversation(ClientKind.RLWRAP) {
        alice.say(LONG_MESSAGE)
        val shown = "alice: $LONG_MESSAGE"
        bobSees(shown.take(80), shown.drop(80), "bob:")
    }

    @Test
    fun `with rlwrap on the sent line stays and a message after it comes above the new prompt`() = conversation(ClientKind.RLWRAP) { messageAfterSending() }

    @Test
    fun `with rlwrap on a conversation back and forth shows every line once and in order`() = conversation(ClientKind.RLWRAP) { conversation() }

    @Test
    fun `with rlwrap on a message at the moment of Enter comes before or after the sent line`() = conversation(ClientKind.RLWRAP) { messageAtEnter() }

    @Test
    fun `with rlwrap on Backspace after a message erases only the typed text`() = conversation(ClientKind.RLWRAP) { backspaceAfterMessage() }

    @Test
    fun `with rlwrap on the cursor goes back to the prompt when Backspace erased the typed text`() = conversation(ClientKind.RLWRAP) { cursorAfterBackspace() }

    @Test
    fun `with rlwrap on a typed line longer than a row stays whole when a message comes`() = conversation(ClientKind.RLWRAP) {
        typeLongLineAndReceive()
        bobSees("alice: hello", "bob: " + LONG_TYPED.take(75), LONG_TYPED.drop(75))
    }

    @Test
    fun `with rlwrap on the cursor stays at the end of a typed line longer than a row`() = conversation(ClientKind.RLWRAP) {
        typeLongLineAndReceive()
        bobSees("alice: hello", "bob: " + LONG_TYPED.take(75), LONG_TYPED.drop(75))
        bobsCursorIs(column = LONG_TYPED.length - 75, row = header.size + 2)
    }

    @Test
    fun `with rlwrap on a typed line longer than a row is sent whole`() = conversation(ClientKind.RLWRAP) { splitLineSentWhole() }

    @Test
    fun `with rlwrap on a message at the bottom of the screen scrolls the screen and keeps the typed line`() = conversation(ClientKind.RLWRAP) { messageAtBottom() }

    @Test
    fun `with rlwrap on the cursor stays at the end of the typed text at the bottom of the screen`() = conversation(ClientKind.RLWRAP) { cursorAtBottom() }

    @Test
    fun `with rlwrap on both users typing see the other's message above their own typed line`() = conversation(ClientKind.RLWRAP) { bothTyping() }

    // ---- the situations, the same in both modes

    private fun Conversation.messageToIdle() {
        alice.say("hello")
        bobSees("alice: hello", "bob:")
    }

    private fun Conversation.cursorAfterMessageToIdle() {
        messageToIdle()
        bobsCursorIs(column = PROMPT_COLUMN, row = header.size + 1)
    }

    private fun Conversation.messageWhileTyping() {
        bobTypes("szia")
        alice.say("hello")
        bobSees("alice: hello", "bob: szia")
    }

    private fun Conversation.cursorAfterMessageWhileTyping() {
        messageWhileTyping()
        bobsCursorIs(column = PROMPT_COLUMN + "szia".length, row = header.size + 1)
    }

    private fun Conversation.typingGoesOn() {
        messageWhileTyping()
        bob.type(" mi van")
        bobSees("alice: hello", "bob: szia mi van")
    }

    private fun Conversation.severalMessages() {
        bobTypes("szia")
        for (number in 1..3) alice.say("hello $number")
        bobSees("alice: hello 1", "alice: hello 2", "alice: hello 3", "bob: szia")
    }

    private fun Conversation.messageAfterSending() {
        bobTypes("szia")
        bob.pressEnter()
        bobSees("bob: szia", "bob:")
        alice.say("hello")
        bobSees("bob: szia", "alice: hello", "bob:")
    }

    private fun Conversation.conversation() {
        val rows = mutableListOf<String>()
        for (round in 1..3) {
            alice.say("question $round")
            rows += "alice: question $round"
            bobSees(*(rows + "bob:").toTypedArray())
            bobTypes("answer $round")
            bob.pressEnter()
            rows += "bob: answer $round"
            bobSees(*(rows + "bob:").toTypedArray())
        }
    }

    private fun Conversation.messageAtEnter() {
        bobTypes("szia")
        alice.type("hello")
        bob.pressEnter()
        alice.pressEnter()
        val after = TmuxScreen(header + listOf("bob: szia", "alice: hello", "bob:"))
        val before = TmuxScreen(header + listOf("alice: hello", "bob: szia", "bob:"))
        bob.awaitScreen("the sent line and the message, in either order") { it == after || it == before }
    }

    private fun Conversation.backspaceAfterMessage() {
        messageWhileTyping()
        bob.backspace("szia".length)
        bobSees("alice: hello", "bob:")
        bob.type("x")
        bobSees("alice: hello", "bob: x")
    }

    private fun Conversation.cursorAfterBackspace() {
        messageWhileTyping()
        bob.backspace("szia".length)
        bobSees("alice: hello", "bob:")
        bobsCursorIs(column = PROMPT_COLUMN, row = header.size + 1)
    }

    private fun Conversation.typeLongLineAndReceive() {
        bobTypes(LONG_TYPED)
        alice.say("hello")
    }

    private fun Conversation.splitLineSentWhole() {
        typeLongLineAndReceive()
        bob.awaitScreen("alice's message") { it.count("alice: hello") == 1 }
        bob.pressEnter()
        alice.awaitScreen(
            TmuxScreen.of(
                "Welcome, alice! Type /help for commands.",
                "alice: hello",
                "bob: " + "x".repeat(60),
                "y".repeat(39),
                "alice:",
            ),
        )
    }

    // Empty lines move the prompt down a row each, without counting against the message limit. One at a
    // time: Enters that reach the server together get one prompt, while the terminal shows a row for each.
    private fun Conversation.fillScreen() {
        val full = TmuxScreen(List(SCREEN_ROWS) { "bob:" })
        while (true) {
            val before = bob.screen()
            if (before == full) return
            bob.pressEnter()
            bob.awaitScreen("a new prompt row") { it != before }
        }
    }

    private fun Conversation.messageAtBottom() {
        fillScreen()
        bob.type("szia")
        bob.awaitScreen("the typed text") { it.lastRow == "bob: szia" }
        alice.say("hello")
        bob.awaitScreen(TmuxScreen(List(SCREEN_ROWS - 2) { "bob:" } + listOf("alice: hello", "bob: szia")))
    }

    private fun Conversation.cursorAtBottom() {
        messageAtBottom()
        assertEquals(PROMPT_COLUMN + "szia".length to SCREEN_ROWS - 1, bob.cursor(), "bob's cursor")
    }

    private fun Conversation.bothTyping() {
        bobTypes("foo")
        alice.type("bar")
        alice.pressEnter()
        bobSees("alice: bar", "bob: foo")
        alice.type("baz")
        alice.awaitScreen("alice's typed text") { it.lastRow == "alice: baz" }
        bob.pressEnter()
        alice.awaitScreen(
            TmuxScreen.of("Welcome, alice! Type /help for commands.", "alice: bar", "bob: foo", "alice: baz"),
        )
    }

    // ---- the conversation around each test

    /** bob runs [kind], alice a plain ssh -T; [header] is what bob's screen shows above the conversation. */
    private class Conversation(val bob: ScreenUser, val alice: ScreenUser, val header: List<String>) {
        /** Waits until bob's screen is [header] and then [rows]. */
        fun bobSees(vararg rows: String) = bob.awaitScreen(TmuxScreen(header + rows))

        /** Types [text] and waits until bob's screen shows it after his prompt. */
        fun bobTypes(text: String) {
            bob.type(text)
            bob.awaitScreen("'$text' typed") { it.rows.joinToString("").endsWith("bob: $text") }
        }

        fun bobsCursorIs(column: Int, row: Int) = assertEquals(column to row, bob.cursor(), "bob's cursor")

        fun ScreenUser.say(text: String) {
            type(text)
            pressEnter()
        }
    }

    private fun conversation(kind: ClientKind, test: Conversation.() -> Unit) = withServer { server ->
        val tmux = Tmux()
        try {
            val bob = ScreenUser(tmux, server, "bob", kind)
            val alice = ScreenUser(tmux, server, "alice", ClientKind.PLAIN)
            val aliceTag = "alice (${shortFingerprintOf(server, "alice")})"
            val joined = "* $aliceTag joined"
            val header = when (kind) {
                ClientKind.PLAIN -> listOf(WELCOME_BOB, joined)
                ClientKind.RLWRAP -> listOf(WELCOME_BOB, "bob: /rlwrap on", "* rlwrap on", joined)
            }
            val conversation = Conversation(bob, alice, header)
            conversation.bobSees("bob:")
            conversation.test()
        } finally {
            tmux.close()
        }
    }

    // The part of [user]'s key's fingerprint that the server shows next to a nick.
    private fun shortFingerprintOf(server: TestServer, user: String): String {
        val keygen = TestProcess(listOf("ssh-keygen", "-l", "-E", "sha256", "-f", server.clientKeyPathOf(user)))
        keygen.awaitExit()
        return keygen.outputSoFar.substringAfter(FINGERPRINT_PREFIX).take(SHORT_FINGERPRINT_LENGTH)
    }
}

// Words of 4 letters: 99 characters, longer than a row.
private val LONG_MESSAGE = "aaaa ".repeat(20).trimEnd()
