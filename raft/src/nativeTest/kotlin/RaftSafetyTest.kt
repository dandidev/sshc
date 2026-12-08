package io.github.dandidev.sshc.raft

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

private const val SEEDS = 200

/** Random runs of a simulated cluster, each checked against the rules of Raft's safety. */
class RaftSafetyTest {
    @Test
    fun `random runs with lost messages stopped nodes and cut networks break no rule of safety`() {
        val results = (1..SEEDS).associateWith { RandomRun(it).play() }
        val broken = results.filterValues { it.broke.isNotEmpty() }
        if (broken.isNotEmpty()) fail(broken.entries.joinToString("\n") { (seed, result) -> "seed $seed: ${result.broke.joinToString("; ")}" })
        // The runs must have gone through what they are about: leaders that changed, and commands that got through.
        val terms = results.values.map { result -> result.leaders.map { it.first }.toSet().size }
        assertTrue(terms.average() >= 3, "too few leaders a run: ${terms.average()}")
        // A command given to a leader cut off from the others is rightly lost, so some runs commit only their last one.
        val withCommands = results.values.count { (it.applied?.size ?: 0) > 1 }
        assertTrue(withCommands >= SEEDS * 9 / 10, "only $withCommands of $SEEDS runs committed more than their last command")
    }

    @Test
    fun `a cluster whose nodes lose what they said was on disk is found out`() {
        val broken = (1..10).map { RandomRun(it, forgetful = setOf(2, 3)).play() }.filter { it.broke.isNotEmpty() }
        assertTrue(broken.size >= 5, "only ${broken.size} of 10 broken runs were found out")
    }

    @Test
    fun `a seed plays the same run again and another seed another`() {
        assertEquals(RandomRun(7).play(), RandomRun(7).play())
        assertTrue(RandomRun(7).play() != RandomRun(8).play())
    }
}
