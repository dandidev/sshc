package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.config.MIN_WRITE_INTERVAL
import io.github.dandidev.sshc.load.config.LoadConfig
import io.github.dandidev.sshc.load.config.Role
import io.github.dandidev.sshc.load.config.RoleMix
import io.github.dandidev.sshc.load.script.ClientScript
import io.github.dandidev.sshc.load.script.Scenario
import io.github.dandidev.sshc.load.script.Step
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class PersonasTest {
    private val config = LoadConfig(users = 40, duration = 600.seconds, joinWindow = 60.seconds, settleBefore = 30.seconds, settleAfter = 30.seconds)
    private val scenario: Scenario = chatScenario(config, Random(1))
    private val chatEnd = config.settleBefore + config.duration

    private fun scriptOf(bot: Int): ClientScript = scenario.scripts.single { it.name == botName(bot) }
    private fun botsWith(role: Role) = (0 until config.users).filter { RoleMix(config.users).roleOf(it) == role }
    private fun List<Step>.writes() = filter { it is Step.Say }

    @Test
    fun `every bot has a script of its own named for it`() {
        assertEquals((0 until config.users).map(::botName), scenario.scripts.map { it.name })
    }

    @Test
    fun `everyone joins within the join window after the wait before and quits within the leave window before the chat ends`() {
        for (script in scenario.scripts) {
            val steps = script.steps
            val join = steps.first() as Step.WaitUntil
            assertTrue(join.at >= config.settleBefore && join.at < config.settleBefore + config.joinWindow, "${script.name} joins at ${join.at}")
            assertEquals(Step.Connect, steps[1])
            assertEquals(Step.Quit, steps.last(), script.name)
            val quit = steps[steps.lastIndex - 1] as Step.WaitUntil
            assertTrue(quit.at > chatEnd - config.leaveWindow && quit.at <= chatEnd, "${script.name} quits at ${quit.at}")
        }
    }

    @Test
    fun `the bots quit one by one and not together`() {
        val quits = scenario.scripts.map { (it.steps[it.steps.lastIndex - 1] as Step.WaitUntil).at }
        assertEquals(config.users, quits.toSet().size)
    }

    @Test
    fun `readers only read`() {
        for (bot in botsWith(Role.READER)) assertTrue(scriptOf(bot).steps.writes().isEmpty(), botName(bot))
    }

    @Test
    fun `talkers and occasional users say lines in the room`() {
        for (bot in botsWith(Role.TALKER)) {
            val steps = scriptOf(bot).steps
            assertTrue(steps.any { it is Step.Say }, botName(bot))
        }
        assertTrue(botsWith(Role.OCCASIONAL).flatMap { scriptOf(it).steps }.any { it is Step.Say })
    }

    @Test
    fun `no bot writes faster than the server allows`() {
        for (script in scenario.scripts) {
            val gaps = script.steps.filterIsInstance<Step.Wait>().map { it.duration }
            assertTrue(gaps.all { it >= MIN_WRITE_INTERVAL }, "${script.name}: $gaps")
        }
    }

    @Test
    fun `together the bots write about as many lines as the config asks for`() {
        val lines = scenario.scripts.sumOf { script -> script.steps.count { it is Step.Say } }
        val expected = MeanGaps(config).messagesPerSecond * config.duration.inWholeSeconds
        assertTrue(lines > expected * 0.7 && lines < expected * 1.3, "$lines lines, expected about $expected")
    }

    @Test
    fun `the same seed gives the same scripts and another seed another`() {
        fun steps(seed: Int) = chatScenario(config, Random(seed)).scripts.map { it.steps }
        assertEquals(steps(1), steps(1))
        assertTrue(steps(1) != steps(2))
    }

    @Test
    fun `a run with one bot of each kind still makes sense`() {
        val small = LoadConfig(users = 4, duration = 60.seconds, joinWindow = 10.seconds, settleBefore = Duration.ZERO, settleAfter = Duration.ZERO)
        assertEquals(4, chatScenario(small, Random(1)).scripts.size)
    }

    private val churning = config.copy(stay = 90.seconds, away = 20.seconds, abrupt = 0.4)
    private val churnScenario: Scenario = chatScenario(churning, Random(1))

    private fun churnScriptOf(bot: Int) = churnScenario.scripts.single { it.name == botName(bot) }

    @Test
    fun `with a stay every bot of every kind leaves and comes back`() {
        for (script in churnScenario.scripts) {
            assertTrue(script.steps.count { it == Step.Connect } > 1, script.name)
        }
        for (role in Role.entries) {
            assertTrue(botsWith(role).isNotEmpty(), "$role")
        }
    }

    @Test
    fun `each visit starts at a time of its own with a join and ends with a leave that is at a time too`() {
        for (script in churnScenario.scripts) {
            script.steps.forEachIndexed { index, step ->
                if (step == Step.Connect || step == Step.Quit || step == Step.Vanish || step == Step.Reset) {
                    assertTrue(script.steps[index - 1] is Step.WaitUntil, "${script.name}: $step at $index")
                }
            }
            assertEquals(Step.Quit, script.steps.last(), script.name)
            val quit = (script.steps[script.steps.lastIndex - 1] as Step.WaitUntil).at
            val end = churning.settleBefore + churning.duration
            assertTrue(quit > end - churning.leaveWindow && quit <= end, "${script.name} quits at $quit")
        }
    }

    @Test
    fun `the leaves in the middle are quits and crashes and resets and the last is a quit`() {
        val leaves = churnScenario.scripts.flatMap { script -> script.steps.filter { it == Step.Quit || it == Step.Vanish || it == Step.Reset } }
        assertTrue(Step.Vanish in leaves && Step.Reset in leaves && Step.Quit in leaves)
        assertEquals(churning.users, churnScenario.scripts.count { it.steps.last() == Step.Quit })
    }

    @Test
    fun `with a stay the same seed still gives the same scripts`() {
        assertEquals(churnScenario.scripts.map { it.steps }, chatScenario(churning, Random(1)).scripts.map { it.steps })
    }

    @Test
    fun `a pause of one to five seconds is one message every three seconds`() {
        assertEquals(1 / 3.0, MeanGaps(LoadConfig()).messagesPerSecond)
    }
}
