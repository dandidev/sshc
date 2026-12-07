package io.github.dandidev.sshc.load.fault

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class FaultPlansTest {
    private val allCases = FAULT_PLANS.getValue("all-cases").steps

    @Test
    fun `all the cases kill the leader and a follower and stop one and freeze one shortly and one for long`() {
        assertEquals(FaultStep.Kill(NodeRef.Leader), allCases.filterIsInstance<FaultStep.Kill>().first())
        assertTrue(FaultStep.Kill(NodeRef.Follower) in allCases)
        assertTrue(FaultStep.Stop(NodeRef.Follower) in allCases)
        assertEquals(listOf(5.seconds, 15.seconds), allCases.filterIsInstance<FaultStep.Freeze>().map { it.duration })
    }

    @Test
    fun `every node taken down in a plan is started again`() {
        for (plan in FAULT_PLANS.values) {
            val down = plan.steps.indices.filter { plan.steps[it] is FaultStep.Kill || plan.steps[it] is FaultStep.Stop }
            val restarted = plan.steps.filterIsInstance<FaultStep.Restart>().map { it.node }
            for (step in down) assertTrue(NodeRef.DoneTo(step) in restarted, "${plan.name}: step $step")
        }
    }

    @Test
    fun `the plans are found by their names`() {
        assertEquals(setOf("all-cases", "leader-kill"), FAULT_PLANS.keys)
        assertTrue(FAULT_PLANS.all { (name, plan) -> name == plan.name })
    }
}
