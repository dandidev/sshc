package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.LoadConfig
import io.github.dandidev.sshc.load.Role
import io.github.dandidev.sshc.load.script.Step
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class CrowdTest {
    private val config = LoadConfig(
        users = 50, duration = 300.seconds, joinWindow = 10.seconds, settleBefore = 10.seconds, settleAfter = 10.seconds,
        minGap = 100.milliseconds, maxGap = 150.milliseconds, stay = 60.seconds, away = 10.seconds, abrupt = 0.3, maxPresent = 20,
    )
    private val scenario = crowd(config, Random(1))
    private val plan = crowdVisits(config, Random(1))

    @Test
    fun `every bot has a script of its own and joins once for each visit of its plan`() {
        assertEquals((0 until config.users).map(::botName), scenario.scripts.map { it.name })
        for ((bot, script) in scenario.scripts.withIndex()) {
            assertEquals(plan[bot].size, script.steps.count { it == Step.Connect }, script.name)
        }
    }

    @Test
    fun `every visit ends as its plan says`() {
        for ((bot, script) in scenario.scripts.withIndex()) {
            val leaves = script.steps.filter { it == Step.Quit || it == Step.Vanish || it == Step.Reset }
            val expected = plan[bot].map { visit ->
                when (visit.leave) {
                    Leave.QUIT -> Step.Quit
                    Leave.VANISH -> Step.Vanish
                    Leave.RESET -> Step.Reset
                }
            }
            assertEquals(expected, leaves, script.name)
        }
    }

    @Test
    fun `talkers and occasional bots say lines and the others only read`() {
        val speakers = (0 until config.users).filter { config.roleOf(it) == Role.TALKER || config.roleOf(it) == Role.OCCASIONAL }
        assertTrue(speakers.any { bot -> scenario.scripts[bot].steps.any { it is Step.Say } })
        for (bot in (0 until config.users).filter { config.roleOf(it) == Role.READER }) {
            assertTrue(scenario.scripts[bot].steps.none { it is Step.Say }, "reader $bot")
        }
    }

    @Test
    fun `it needs a finite stay`() {
        assertFailsWith<IllegalArgumentException> { crowd(config.copy(stay = kotlin.time.Duration.INFINITE), Random(1)) }
    }

    @Test
    fun `it has no private rooms and no notes`() {
        assertFailsWith<IllegalArgumentException> { crowd(config.copy(privateShare = 0.2), Random(1)) }
    }
}
