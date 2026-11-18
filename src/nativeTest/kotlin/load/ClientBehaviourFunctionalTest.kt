@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)

package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.TestClient
import io.github.dandidev.sshc.withServer
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val BOUND_FOR_THE_READ_MS = 50

/** What the load generator assumes about libssh as a client, each pinned down on its own. */
class ClientBehaviourFunctionalTest {
    private fun TestClient.drainUntil(text: String) {
        val start = TimeSource.Monotonic.markNow()
        val seen = StringBuilder()
        while (text !in seen) {
            if (start.elapsedNow() > 5.seconds) fail("no '$text' in: $seen")
            seen.append((takeAvailableOrNull() ?: fail("connection ended, no '$text' in: $seen")).decodeToString())
        }
    }

    @Test
    fun `a read with nothing to read returns at once and empty`() = withServer { server ->
        val alice = server.connect("alice")
        alice.await("Welcome")
        alice.await(": ") // the prompt: from here on the server has nothing more to say

        val start = TimeSource.Monotonic.markNow()
        val bytes = assertNotNull(alice.takeAvailableOrNull())

        assertEquals(0, bytes.size)
        assertTrue(start.elapsedNow() < BOUND_FOR_THE_READ_MS.milliseconds, "the read waited ${start.elapsedNow()}")
    }

    @Test
    fun `a read finds what has arrived`() = withServer { server ->
        val alice = server.connect("alice")
        alice.drainUntil("Welcome")
    }

    @Test
    fun `a read reports a connection the server ended`() = withServer { server ->
        val alice = server.connect("alice")
        alice.await("Welcome")
        server.stop()

        val start = TimeSource.Monotonic.markNow()
        while (alice.takeAvailableOrNull() != null) {
            if (start.elapsedNow() > 5.seconds) fail("the end of the connection was never reported")
        }
        assertNull(alice.takeAvailableOrNull())
    }

    @Test
    fun `a client logged in on one thread keeps working on another`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val otherThread = newSingleThreadContext("login")
        val alice = runBlocking { withContext(otherThread) { server.connect("alice") } }
        otherThread.close()

        alice.await("Welcome")
        bob.await("joined")
        alice.send("hello\r")
        bob.await("hello")
    }

    // The load run counts a bot as present from its welcome: from then on it must get everything said.
    @Test
    fun `a user who has seen the welcome gets the next message`() = withServer { server ->
        val bob = server.connect("bob")
        bob.await("Welcome")
        val alice = server.connect("alice")
        alice.await("Welcome")

        bob.send("first after the welcome\r")

        alice.await("first after the welcome")
    }

    // The load run's private pairs expect exactly this of the server: a message to someone who is not in the room is
    // only a notice to them; when they write back they go in, and the room's earlier lines, their own new one
    // included, are shown to them as its history; after that each line arrives live as text; and nobody in a
    // private room gets `#main`. Found by looking: the pairs' opening lines are ignored for the history's sake.
    @Test
    fun `a private message is text only once the partner is in the room and the room leaves main`() =
        withServer { server ->
            val alice = server.connect("alice")
            alice.await("Welcome")
            val bob = server.connect("bob")
            bob.await("Welcome")
            val dave = server.connect("dave")
            dave.await("Welcome")

            alice.send("@bob first\r")
            val notice = visible(bob.await("wrote to you"))
            assertTrue("first" !in notice, "the text reached Bob who is not in the room: $notice")

            bob.send("@alice reply\r")
            val entering = visible(bob.await("reply"))
            assertTrue("@alice alice: first" in entering, "no history when Bob went in: $entering")
            assertTrue("@bob bob: reply" in visible(alice.await("reply")))

            alice.send("@bob second\r")
            val afterEntering = StringBuilder(visible(bob.await("second")))
            dave.send("said in main\r") // Alice and Bob are in their room, and aren't members of #main
            dave.send("another\r")
            alice.send("@bob third\r")
            afterEntering.append(visible(bob.await("third")))

            assertTrue("@alice alice: second" in afterEntering, "$afterEntering")
            assertTrue("@alice alice: third" in afterEntering, "$afterEntering")
            assertTrue("said in main" !in afterEntering && "another" !in afterEntering, "main reached a room: $afterEntering")
        }

    // The load run's notes: a bot in `#main` writes to a bot who is in a room with another and goes back at once with
    // `/go #main`. Writing takes the sender into that room; the one in the room gets only the notice; the way back
    // shows the sender `* you are in #main` and the last messages of `#main`, which the run must not count again.
    @Test
    fun `a note from main takes the sender to the room and back with the history and tells the other only by notice`() =
        withServer { server ->
            val alice = server.connect("alice")
            alice.await("Welcome")
            val bob = server.connect("bob")
            bob.await("Welcome")
            val carol = server.connect("carol")
            carol.await("Welcome")
            val dave = server.connect("dave")
            dave.await("Welcome")
            bob.send("@carol hello\r")
            carol.await("wrote to you")
            carol.send("@bob hello\r") // Bob and Carol are in their room now, out of #main
            bob.await("hello")
            dave.send("before the note\r")
            alice.await("before the note")

            alice.send("@bob a note\r")
            alice.send("/go #main\r")
            val notice = visible(bob.await("wrote to you"))
            val back = visible(alice.await("before the note")) // the history comes after the line that says she is back
            dave.send("after the note\r")
            val live = visible(alice.await("after the note"))

            assertTrue("a note" !in notice, "the text reached Bob who is in another room: $notice")
            assertTrue("* you are in #main" in back, "no sign that Alice is back in main: $back")
            assertTrue("after the note" in live)
        }
}

private val TERMINAL_CODES = Regex("\u001b\\[[0-9;]*[A-Za-z]")

private fun visible(text: String) = text.replace(TERMINAL_CODES, "")
