package io.github.dandidev.sshc.load.script

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class ClientScriptTest {
    private fun script(vararg steps: Step) = ClientScript("alice", steps.toList())

    @Test
    fun `a client can wait before it connects and between steps`() {
        assertEquals(4, script(Step.Wait(1.seconds), Step.WaitUntil(5.seconds), Step.Connect, Step.Wait(1.seconds)).steps.size)
    }

    @Test
    fun `nothing but waiting is possible before the client connects`() {
        listOf(Step.Say("hi"), Step.SayPrivately("bob", "hi"), Step.GoTo(Destination.Main), Step.Quit, Step.Vanish, Step.Reset)
            .forEach { step ->
                val problem = assertFailsWith<IllegalArgumentException>("$step") { script(step) }
                assertTrue("alice" in problem.message.orEmpty() && "not connected" in problem.message.orEmpty(), problem.message)
            }
    }

    @Test
    fun `a client that is connected cannot connect again`() {
        assertFailsWith<IllegalArgumentException> { script(Step.Connect, Step.Connect) }
    }

    @Test
    fun `after a quit or an end of the connection the client can connect again but do nothing else`() {
        listOf(Step.Quit, Step.Vanish, Step.Reset).forEach { ending ->
            script(Step.Connect, ending, Step.Wait(1.seconds), Step.Connect, Step.Say("back"))
            assertFailsWith<IllegalArgumentException>("$ending") { script(Step.Connect, ending, Step.Say("gone")) }
        }
    }

    @Test
    fun `a script has a name and at least one step`() {
        assertFailsWith<IllegalArgumentException> { ClientScript("", listOf(Step.Connect)) }
        assertFailsWith<IllegalArgumentException> { ClientScript("alice", emptyList()) }
    }

    @Test
    fun `a scenario needs clients with different names`() {
        val alice = script(Step.Connect)
        assertFailsWith<IllegalArgumentException> { Scenario("empty", emptyList()) }
        assertFailsWith<IllegalArgumentException> { Scenario("twins", listOf(alice, alice)) }
        assertEquals(1, Scenario("one", listOf(alice)).scripts.size)
    }
}
