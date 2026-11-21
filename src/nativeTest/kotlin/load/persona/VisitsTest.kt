package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.LoadConfig
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class VisitsTest {
    private val chatEnd = 600.seconds
    private val config = LoadConfig(duration = 600.seconds, joinWindow = 20.seconds, settleBefore = Duration.ZERO, stay = 60.seconds, away = 20.seconds, abrupt = 0.5)

    private fun visits(seed: Int = 1, config: LoadConfig = this.config) = visitsOf(config, Random(seed), firstJoin = 10.seconds, chatEnd = chatEnd)

    @Test
    fun `without a stay there is one visit from the first join to the end of the chat and it ends with a quit`() {
        assertEquals(listOf(Visit(10.seconds, chatEnd, Leave.QUIT)), visits(config = config.copy(stay = Duration.INFINITE)))
    }

    @Test
    fun `the visits follow one another inside the chat with a time away between them`() {
        for (seed in 1..20) {
            val visits = visits(seed)
            assertEquals(10.seconds, visits.first().start)
            assertEquals(chatEnd, visits.last().end)
            visits.zipWithNext().forEach { (before, after) ->
                assertTrue(after.start - before.end >= config.away / 2, "$seed: $before then $after")
            }
            assertTrue(visits.all { it.start < it.end }, "$visits")
        }
    }

    @Test
    fun `a stay is between half and one and a half times the configured one but for the last`() {
        for (seed in 1..20) {
            visits(seed).dropLast(1).forEach { assertTrue(it.end - it.start in 30.seconds..90.seconds, "$it") }
        }
    }

    @Test
    fun `only the last visit is sure to end with a quit and the others crash or reset at about the share asked`() {
        val leaves = (1..40).flatMap { visits(it).dropLast(1) }.map { it.leave }
        assertTrue(leaves.size > 200)
        val abruptShare = leaves.count { it != Leave.QUIT }.toDouble() / leaves.size
        assertTrue(abruptShare in 0.4..0.6, "$abruptShare")
        assertTrue(Leave.VANISH in leaves && Leave.RESET in leaves)
        assertTrue((1..40).all { visits(it).last().leave == Leave.QUIT })
    }

    @Test
    fun `after a crash or a reset the bot stays away at least as long as the server keeps the lost user`() {
        for (seed in 1..20) {
            visits(seed).zipWithNext().filter { (before, _) -> before.leave != Leave.QUIT }.forEach { (before, after) ->
                assertTrue(after.start - before.end >= 30.seconds + config.away / 2, "$before then $after")
            }
        }
    }

    @Test
    fun `no abrupt share means every visit ends with a quit`() {
        assertTrue((1..10).all { seed -> visits(seed, config.copy(abrupt = 0.0)).all { it.leave == Leave.QUIT } })
    }

    @Test
    fun `the same seed gives the same visits`() {
        assertEquals(visits(3), visits(3))
        assertTrue(visits(3) != visits(4))
    }
}
