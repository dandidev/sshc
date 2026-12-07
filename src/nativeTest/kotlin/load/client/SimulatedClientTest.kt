package io.github.dandidev.sshc.load.client

import io.github.dandidev.sshc.load.script.ClientScript
import io.github.dandidev.sshc.load.script.client
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SimulatedClientTest {
    private val events = mutableListOf<ClientEvent>()
    private val logins = mutableListOf<Int>()
    private val loginRequests: Int get() = logins.size
    private val keyboard = FakeKeyboard()
    private val link = FakeLink()

    private fun simulated(script: ClientScript, interval: Duration = Duration.ZERO, mayQuit: (Duration) -> Boolean = { true }) =
        SimulatedClient(script, WritePacer(interval), requestLogin = { logins += it }, onEvent = { events += it }, mayQuit = mayQuit)

    // The login has finished and the welcome has come.
    private fun SimulatedClient.letIn(at: Duration, nick: String? = "alice") {
        loggedIn(keyboard, link, at)
        link.nick = nick
    }

    @Test
    fun `a client waits and then asks for its login and is joined when the welcome has come`() {
        val alice = simulated(client("alice") { wait(5.seconds); connect(); say("hi") })
        alice.advance(Duration.ZERO)
        alice.advance(4.seconds)
        assertEquals(0, loginRequests)
        alice.advance(5.seconds)
        assertEquals(1, loginRequests)

        alice.loggedIn(keyboard, link, 5.seconds)
        alice.advance(6.seconds)
        assertTrue(events.isEmpty(), "no welcome yet")
        link.nick = "alice"
        alice.advance(7.seconds)

        assertEquals(listOf(ClientEvent.Joined("alice"), ClientEvent.Said("alice", "hi")), events)
        assertEquals(listOf("say hi"), keyboard.sent)
        assertTrue(alice.isDone)
    }

    @Test
    fun `a write waits for the pacer`() {
        val alice = simulated(client("alice") { connect(); say("one"); say("two") }, interval = 1.seconds)
        alice.advance(Duration.ZERO)
        alice.letIn(Duration.ZERO)
        alice.advance(Duration.ZERO)
        assertEquals(listOf("say one"), keyboard.sent)
        alice.advance(999.milliseconds)
        assertEquals(listOf("say one"), keyboard.sent)
        alice.advance(1.seconds)
        assertEquals(listOf("say one", "say two"), keyboard.sent)
    }

    @Test
    fun `a wait counts from the end of the step before`() {
        val alice = simulated(client("alice") { connect(); say("one"); wait(3.seconds); say("two") })
        alice.advance(Duration.ZERO)
        alice.letIn(Duration.ZERO)
        alice.advance(10.seconds)
        assertEquals(listOf("say one"), keyboard.sent)
        alice.advance(12.seconds)
        assertEquals(listOf("say one"), keyboard.sent, "the wait began when the first line was sent, at 10 s")
        alice.advance(13.seconds)
        assertEquals(listOf("say one", "say two"), keyboard.sent)
    }

    @Test
    fun `a late call keeps the schedule of the waits and does not push them back`() {
        val alice = simulated(client("alice") { connect(); wait(2.seconds); wait(3.seconds); say("on time") })
        alice.advance(Duration.ZERO)
        alice.letIn(Duration.ZERO)
        alice.advance(Duration.ZERO)
        alice.advance(10.seconds)
        assertEquals(listOf("say on time"), keyboard.sent, "both waits were due by 5 s")
    }

    @Test
    fun `waiting until a time ends at that time whatever came before and never sets the schedule back`() {
        val alice = simulated(client("alice") { waitUntil(5.seconds); connect(); waitUntil(2.seconds); say("one"); waitUntil(20.seconds); say("two") })
        alice.advance(Duration.ZERO)
        alice.advance(4.seconds)
        assertEquals(0, loginRequests)
        alice.advance(5.seconds)
        assertEquals(1, loginRequests)
        alice.letIn(8.seconds)
        alice.advance(8.seconds)
        assertEquals(listOf("say one"), keyboard.sent, "the time 2 s had passed, so no wait")
        alice.advance(19.seconds)
        assertEquals(listOf("say one"), keyboard.sent)
        alice.advance(20.seconds)
        assertEquals(listOf("say one", "say two"), keyboard.sent)
    }

    @Test
    fun `after a quit the client stays until the connection is gone and then connects again`() {
        val alice = simulated(client("alice") { connect(); quit(); connect() })
        alice.advance(Duration.ZERO)
        alice.letIn(Duration.ZERO)
        alice.advance(Duration.ZERO)
        assertEquals(listOf("quit"), keyboard.sent)
        assertEquals(listOf(ClientEvent.Joined("alice"), ClientEvent.Left("alice", LeaveCause.QUIT)), events)
        alice.advance(1.seconds)
        assertEquals(1, loginRequests, "the first connection is still there")

        link.isConnected = false
        alice.advance(2.seconds)
        assertEquals(ClientEvent.Closed("alice"), events.last())
        assertEquals(2, loginRequests)
        assertEquals(0, link.closeCalls, "closing is the run's")
    }

    @Test
    fun `a quit waits while the run does not allow it`() {
        var isAllowed = false
        val alice = simulated(client("alice") { connect(); quit() }, mayQuit = { isAllowed })
        alice.advance(Duration.ZERO)
        alice.letIn(Duration.ZERO)
        alice.advance(Duration.ZERO)
        alice.advance(5.seconds)
        assertTrue(keyboard.sent.isEmpty(), "held back")
        assertFalse(alice.isDone)
        isAllowed = true
        alice.advance(5.seconds + 100.milliseconds)
        assertEquals(listOf("quit"), keyboard.sent)
    }

    @Test
    fun `a client that is still connected when its quit has had its time has failed`() {
        val alice = simulated(client("alice") { connect(); quit() })
        alice.advance(Duration.ZERO)
        alice.letIn(Duration.ZERO)
        alice.advance(Duration.ZERO)
        alice.advance(QUIT_WAIT)
        assertEquals(ClientEvent.Failed("alice", FailureKind.QUIT, "the connection did not close after the quit"), events.last())
        assertTrue(alice.isDone)
    }

    @Test
    fun `vanishing and resetting end the connection at once and the client goes on`() {
        listOf("vanish" to LeaveCause.VANISH, "reset" to LeaveCause.RESET).forEach { (ended, cause) ->
            events.clear()
            logins.clear()
            val bobKeyboard = FakeKeyboard()
            val bobLink = FakeLink()
            val script = client("bob") { connect(); if (cause == LeaveCause.VANISH) vanish() else reset(); connect() }
            val bob = simulated(script)
            bob.advance(Duration.ZERO)
            bob.loggedIn(bobKeyboard, bobLink, Duration.ZERO)
            bobLink.nick = "bob"
            bob.advance(Duration.ZERO)
            assertEquals(ended, bobLink.endedBy)
            assertTrue(bobKeyboard.sent.isEmpty())
            assertEquals(listOf(ClientEvent.Joined("bob"), ClientEvent.Left("bob", cause), ClientEvent.Closed("bob")), events)
            assertEquals(2, loginRequests)
            assertEquals(0, bobLink.closeCalls)
        }
    }

    @Test
    fun `a login that failed ends the client`() {
        val alice = simulated(client("alice") { connect(); say("never") })
        alice.advance(Duration.ZERO)
        alice.loginFailed("connect failed: refused", Duration.ZERO)
        alice.advance(1.seconds)
        assertEquals<List<ClientEvent>>(listOf(ClientEvent.Failed("alice", FailureKind.LOGIN, "connect failed: refused")), events)
        assertTrue(alice.isDone)
    }

    @Test
    fun `a welcome that never comes ends the client`() {
        val alice = simulated(client("alice") { connect(); say("never") })
        alice.advance(Duration.ZERO)
        alice.loggedIn(keyboard, link, Duration.ZERO)
        alice.advance(WELCOME_WAIT)
        assertEquals<List<ClientEvent>>(listOf(ClientEvent.Failed("alice", FailureKind.WELCOME, "no welcome after the login")), events)
        assertTrue(keyboard.sent.isEmpty())
    }

    @Test
    fun `a connection that ends by itself is left and the client logs in again and goes on with the wait it was in`() {
        val alice = simulated(client("alice") { connect(); wait(10.seconds); say("later") })
        alice.advance(Duration.ZERO)
        alice.letIn(Duration.ZERO)
        alice.advance(1.seconds)
        link.isConnected = false
        alice.advance(2.seconds)
        assertEquals(listOf(0, 1), logins, "the second login is its next")
        assertEquals(listOf(ClientEvent.Joined("alice"), ClientEvent.Left("alice", LeaveCause.LOST), ClientEvent.Closed("alice")), events)

        val again = FakeLink()
        alice.loggedIn(keyboard, again, 3.seconds)
        again.nick = "alice"
        alice.advance(4.seconds)
        assertEquals(ClientEvent.Joined("alice"), events.last())
        alice.advance(10.seconds)
        assertTrue(keyboard.sent.isEmpty(), "the wait, from the join at 1 s, goes on to its end")
        alice.advance(11.seconds)
        assertEquals(listOf("say later"), keyboard.sent)
        assertTrue(alice.isDone)
    }

    @Test
    fun `a login again whose connection ends before the welcome is a failed try and no leave`() {
        val alice = simulated(client("alice") { connect(); wait(100.seconds) })
        alice.advance(Duration.ZERO)
        alice.letIn(Duration.ZERO)
        alice.advance(1.seconds)
        link.isConnected = false
        alice.advance(2.seconds)
        val refused = FakeLink()
        alice.loggedIn(keyboard, refused, 3.seconds)
        refused.isConnected = false
        alice.advance(4.seconds)
        assertEquals(1, events.count { it is ClientEvent.Left }, "only the visit that was in the room left")
        alice.advance(4.seconds + REJOIN_PAUSE)
        assertEquals(3, loginRequests, "it tries again after the pause")
    }

    @Test
    fun `a lost client whose logins fail tries again after a pause and gives up after the last try`() {
        val alice = simulated(client("alice") { connect(); wait(100.seconds) })
        alice.advance(Duration.ZERO)
        alice.letIn(Duration.ZERO)
        link.isConnected = false
        var now = 1.seconds
        alice.advance(now)
        repeat(REJOIN_TRIES) { attempt ->
            assertEquals(attempt + 2, loginRequests, "login after try $attempt")
            alice.loginFailed("refused", now)
            alice.advance(now + REJOIN_PAUSE - 1.milliseconds)
            assertEquals(attempt + 2, loginRequests, "no login before the pause is over")
            now += REJOIN_PAUSE
            alice.advance(now)
        }
        assertEquals(REJOIN_TRIES + 1, loginRequests)
        assertEquals(ClientEvent.Failed("alice", FailureKind.LOST, "lost, and the $REJOIN_TRIES logins after it failed: refused"), events.last())
        assertTrue(alice.isDone)
    }

    @Test
    fun `a client that has done all its steps is done and sends nothing more`() {
        val alice = simulated(client("alice") { connect() })
        alice.advance(Duration.ZERO)
        alice.letIn(Duration.ZERO)
        alice.advance(Duration.ZERO)
        assertTrue(alice.isDone)
        val count = events.size
        alice.advance(100.seconds)
        assertEquals(count, events.size)
        assertNull(events.firstOrNull { it is ClientEvent.Failed })
    }
}
