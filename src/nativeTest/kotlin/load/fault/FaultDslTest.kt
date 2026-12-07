package io.github.dandidev.sshc.load.fault

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

class FaultDslTest {
    @Test
    fun `the steps are written in order and a step that names a node refers to the one it was done to`() {
        val plan = faults("kill and back") {
            wait(5.seconds)
            val killed = kill(leader)
            awaitLeader()
            restart(killed)
            awaitCaughtUp(killed)
            freeze(node(2), 3.seconds)
            stop(follower)
        }
        assertEquals(
            listOf(
                FaultStep.Wait(5.seconds),
                FaultStep.Kill(NodeRef.Leader),
                FaultStep.AwaitLeader,
                FaultStep.Restart(NodeRef.DoneTo(1)),
                FaultStep.AwaitCaughtUp(NodeRef.DoneTo(1)),
                FaultStep.Freeze(NodeRef.Numbered(2), 3.seconds),
                FaultStep.Stop(NodeRef.Follower),
            ),
            plan.steps,
        )
        assertEquals("kill and back", plan.name)
    }

    @Test
    fun `a node numbered below 1 or a freeze that does not last is refused`() {
        assertFailsWith<IllegalArgumentException> { faults("x") { kill(node(0)) } }
        assertFailsWith<IllegalArgumentException> { faults("x") { freeze(leader, 0.seconds) } }
    }
}
