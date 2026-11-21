package io.github.dandidev.sshc.load.script

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

class ScriptDslTest {
    @Test
    fun `a client script lists its steps in the order they were written`() {
        val script = client("alice") {
            wait(125.seconds)
            waitUntil(300.seconds)
            connect()
            say("Hortyog, mintha legjobb rendin menne dolga;")
            sayPrivately("bob", "hello")
            goToPrivate("bob")
            goToMain()
            quit()
        }
        assertEquals("alice", script.name)
        assertEquals(
            listOf(
                Step.Wait(125.seconds),
                Step.WaitUntil(300.seconds),
                Step.Connect,
                Step.Say("Hortyog, mintha legjobb rendin menne dolga;"),
                Step.SayPrivately("bob", "hello"),
                Step.GoTo(Destination.Private("bob")),
                Step.GoTo(Destination.Main),
                Step.Quit,
            ),
            script.steps,
        )
    }

    @Test
    fun `repeat writes its steps out as many times as asked`() {
        val script = client("alice") {
            connect()
            repeat(3) {
                say("again")
                wait(2.seconds)
            }
            quit()
        }
        assertEquals(
            listOf(Step.Connect) + List(3) { listOf(Step.Say("again"), Step.Wait(2.seconds)) }.flatten() + Step.Quit,
            script.steps,
        )
    }

    @Test
    fun `repeat that is asked no times writes nothing and a negative count is refused`() {
        assertEquals(listOf(Step.Connect), client("alice") { connect(); repeat(0) { say("never") } }.steps)
        assertFailsWith<IllegalArgumentException> { client("alice") { repeat(-1) { wait(1.seconds) } } }
    }

    @Test
    fun `the ways a connection ends are steps of their own`() {
        val script = client("alice") {
            connect()
            vanish()
            connect()
            reset()
        }
        assertEquals(listOf(Step.Connect, Step.Vanish, Step.Connect, Step.Reset), script.steps)
    }

    @Test
    fun `a scenario collects its clients by name`() {
        val scenario = scenario("pair") {
            client("alice") { connect(); say("hi") }
            client("bob") { connect() }
        }
        assertEquals("pair", scenario.name)
        assertEquals(listOf("alice", "bob"), scenario.scripts.map { it.name })
    }
}
