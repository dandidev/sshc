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
}
