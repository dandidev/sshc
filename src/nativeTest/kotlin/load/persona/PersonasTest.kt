package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.LoadConfig
import io.github.dandidev.sshc.load.MIN_WRITE_INTERVAL
import io.github.dandidev.sshc.load.Role
import io.github.dandidev.sshc.load.script.ClientScript
import io.github.dandidev.sshc.load.script.Destination
import io.github.dandidev.sshc.load.script.NOTE_LINE
import io.github.dandidev.sshc.load.script.OPENING_LINE
import io.github.dandidev.sshc.load.script.Scenario
import io.github.dandidev.sshc.load.script.Step
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class PersonasTest {
    private val config = LoadConfig(users = 40, duration = 600.seconds, joinWindow = 60.seconds, settleBefore = 30.seconds, settleAfter = 30.seconds, privateShare = 0.2, notes = 0.3)
    private val scenario: Scenario = chatScenario(config, Random(1))
    private val chatEnd = config.settleBefore + config.duration

    private fun scriptOf(bot: Int): ClientScript = scenario.scripts.single { it.name == botName(bot) }
    private fun botsWith(role: Role) = (0 until config.users).filter { config.roleOf(it) == role }
    private fun List<Step>.writes() = filter { it is Step.Say || it is Step.SayPrivately || it is Step.GoTo }

    @Test
    fun `every bot has a script of its own named for it`() {
        assertEquals((0 until config.users).map(::botName), scenario.scripts.map { it.name })
    }

    @Test
    fun `everyone joins within the join window after the wait before and quits when the chat ends`() {
        for (script in scenario.scripts) {
            val steps = script.steps
            val join = steps.first() as Step.WaitUntil
            assertTrue(join.at >= config.settleBefore && join.at < config.settleBefore + config.joinWindow, "${script.name} joins at ${join.at}")
            assertEquals(Step.Connect, steps[1])
            assertEquals(listOf(Step.WaitUntil(chatEnd), Step.Quit), steps.takeLast(2), script.name)
        }
    }

    @Test
    fun `readers only read`() {
        for (bot in botsWith(Role.READER)) assertTrue(scriptOf(bot).steps.writes().isEmpty(), botName(bot))
    }

    @Test
    fun `talkers and occasional users say lines in the room and some occasional ones write notes`() {
        for (bot in botsWith(Role.TALKER)) {
            val steps = scriptOf(bot).steps
            assertTrue(steps.any { it is Step.Say }, botName(bot))
            assertTrue(steps.none { it is Step.SayPrivately || it is Step.GoTo }, botName(bot))
        }
        val occasional = botsWith(Role.OCCASIONAL).flatMap { scriptOf(it).steps }
        assertTrue(occasional.any { it is Step.Say })
        val notes = occasional.filterIsInstance<Step.SayPrivately>()
        assertTrue(notes.isNotEmpty())
        assertTrue(notes.all { it.text == NOTE_LINE && it.nick in botsWith(Role.PRIVATE).map(::botName) })
    }

    @Test
    fun `a note is followed by going back to the main room and a client writes notes to at most ten others`() {
        for (bot in botsWith(Role.OCCASIONAL)) {
            val steps = scriptOf(bot).steps.writes()
            steps.forEachIndexed { index, step ->
                if (step is Step.SayPrivately) assertEquals(Step.GoTo(Destination.Main), steps[index + 1], botName(bot))
            }
            assertTrue(steps.filterIsInstance<Step.SayPrivately>().map { it.nick }.toSet().size <= 10)
        }
    }

    @Test
    fun `private bots write only to their partner and both open the room at the same time after both have joined`() {
        for (bot in botsWith(Role.PRIVATE)) {
            val partner = config.partnerOf(bot)!!
            val steps = scriptOf(bot).steps
            assertTrue(steps.none { it is Step.Say }, botName(bot))
            assertTrue(steps.filterIsInstance<Step.SayPrivately>().all { it.nick == botName(partner) })
            val opening = steps.indexOf(Step.SayPrivately(botName(partner), OPENING_LINE))
            assertTrue(opening > 1, "the opening line comes after the join")
            val openAt = (steps[opening - 1] as Step.WaitUntil).at
            val partnerSteps = scriptOf(partner).steps
            assertEquals(openAt, (partnerSteps[partnerSteps.indexOf(Step.SayPrivately(botName(bot), OPENING_LINE)) - 1] as Step.WaitUntil).at)
            assertTrue(openAt > (steps.first() as Step.WaitUntil).at && openAt > (partnerSteps.first() as Step.WaitUntil).at)
        }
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
        val noNotes = chatScenario(config.copy(notes = 0.0), Random(1))
        val lines = noNotes.scripts.sumOf { script -> script.steps.count { (it is Step.Say) || (it is Step.SayPrivately && it.text != OPENING_LINE) } }
        val expected = config.messagesPerSecond * config.duration.inWholeSeconds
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
            assertEquals(listOf(Step.WaitUntil(churning.settleBefore + churning.duration), Step.Quit), script.steps.takeLast(2), script.name)
        }
    }

    @Test
    fun `the leaves in the middle are quits and crashes and resets and the last is a quit`() {
        val leaves = churnScenario.scripts.flatMap { script -> script.steps.filter { it == Step.Quit || it == Step.Vanish || it == Step.Reset } }
        assertTrue(Step.Vanish in leaves && Step.Reset in leaves && Step.Quit in leaves)
        assertEquals(churning.users, churnScenario.scripts.count { it.steps.last() == Step.Quit })
    }

    @Test
    fun `a private bot opens its room again in each visit that is long enough`() {
        for (bot in botsWith(Role.PRIVATE)) {
            val steps = churnScriptOf(bot).steps
            val openings = steps.count { it == Step.SayPrivately(botName(config.partnerOf(bot)!!), OPENING_LINE) }
            assertTrue(openings in 1..steps.count { it == Step.Connect }, "${botName(bot)}: $openings")
            assertTrue(steps.none { it is Step.Say })
        }
    }

    @Test
    fun `with a stay the same seed still gives the same scripts`() {
        assertEquals(churnScenario.scripts.map { it.steps }, chatScenario(churning, Random(1)).scripts.map { it.steps })
    }
}
