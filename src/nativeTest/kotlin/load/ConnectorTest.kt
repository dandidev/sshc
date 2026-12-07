package io.github.dandidev.sshc.load

import platform.posix.usleep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val STEP_MICROSECONDS = 1000u
private val TIMEOUT = 5.seconds

class ConnectorTest {
    private val logins = mutableListOf<String>()

    private fun connector(failFor: Set<String> = emptySet(), onLogin: (String) -> Unit = {}) = Connector { name, source, _ ->
        onLogin(name)
        check(name !in failFor) { "refused $name" }
        "$name from $source"
    }

    // Waits for an outcome to arrive, as there is no signal to wait on.
    private fun Connector<String>.awaitOutcomes(count: Int): List<LoginOutcome<String>> {
        val started = TimeSource.Monotonic.markNow()
        val outcomes = mutableListOf<LoginOutcome<String>>()
        while (outcomes.size < count) {
            outcomes += takeOutcomes()
            check(started.elapsedNow() < TIMEOUT) { "only ${outcomes.size} of $count logins came: $outcomes" }
            usleep(STEP_MICROSECONDS)
        }
        return outcomes
    }

    @Test
    fun `logins are done one after another in the order they were asked for`() {
        val connector = connector()
        connector.request("alice", "127.0.0.2")
        connector.request("bob", "127.0.0.3")
        val outcomes = connector.awaitOutcomes(2)
        connector.close()
        assertEquals(
            listOf(LoginOutcome.Joined("alice", "alice from 127.0.0.2"), LoginOutcome.Joined("bob", "bob from 127.0.0.3")),
            outcomes,
        )
    }

    @Test
    fun `a login that fails is told with its reason and the next one still goes`() {
        val connector = connector(failFor = setOf("alice"))
        connector.request("alice", "127.0.0.2")
        connector.request("bob", "127.0.0.2")
        val outcomes = connector.awaitOutcomes(2)
        connector.close()
        assertEquals(LoginOutcome.Failed("alice", "refused alice"), outcomes[0])
        assertTrue(outcomes[1] is LoginOutcome.Joined)
    }

    @Test
    fun `whatever a login throws is a failed login and the thread goes on`() {
        val connector = Connector<String> { name, _, _ -> if (name == "alice") throw AssertionError("no answer in time") else name }
        connector.request("alice", "127.0.0.2")
        connector.request("bob", "127.0.0.2")
        val outcomes = connector.awaitOutcomes(2)
        connector.close()
        assertEquals(LoginOutcome.Failed("alice", "no answer in time"), outcomes[0])
        assertEquals(LoginOutcome.Joined("bob", "bob"), outcomes[1])
    }

    @Test
    fun `nothing is taken twice`() {
        val connector = connector()
        connector.request("alice", "127.0.0.2")
        connector.awaitOutcomes(1)
        connector.close()
        assertTrue(connector.takeOutcomes().isEmpty())
    }

    @Test
    fun `after a stop the logins that were not started are dropped`() {
        val started = mutableListOf<String>()
        lateinit var connector: Connector<String>
        connector = connector(onLogin = { name ->
            started += name
            if (name == "alice") connector.stop() // asked to stop while the first login is going on
        })
        connector.request("alice", "127.0.0.2")
        connector.request("bob", "127.0.0.2")
        val outcomes = connector.awaitOutcomes(1) // the login that was going on finished
        connector.close()
        assertEquals(listOf("alice"), started)
        assertEquals(listOf("alice"), outcomes.map { (it as LoginOutcome.Joined).client })
        assertTrue(connector.takeOutcomes().isEmpty(), "bob was dropped")
    }
}
