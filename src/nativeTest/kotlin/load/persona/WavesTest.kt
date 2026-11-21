package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.LoadConfig
import io.github.dandidev.sshc.load.Role
import io.github.dandidev.sshc.load.script.ClientScript
import io.github.dandidev.sshc.load.script.Step
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class WavesTest {
    // A wave with its valley takes 10 + 60 + 40 = 110 s, so a chat of 300 s has three waves: the last starts at 220 s.
    private val config = LoadConfig(
        users = 50, duration = 300.seconds, joinWindow = 10.seconds, settleBefore = 30.seconds, settleAfter = 30.seconds,
        minGap = 100.milliseconds, maxGap = 150.milliseconds, stay = 60.seconds, away = 40.seconds,
    )
    private val period = 110.seconds
    private val waveCount = 3
    private val scenario = waves(config, Random(1))

    private fun botsWith(role: Role) = (0 until config.users).filter { config.roleOf(it) == role }
    private fun scriptOf(bot: Int): ClientScript = scenario.scripts.single { it.name == botName(bot) }

    // The time the step at [index] waits until, for a step that is a WaitUntil.
    private fun ClientScript.waitedUntil(index: Int): Duration = (steps[index] as Step.WaitUntil).at

    private fun ClientScript.indexesOf(step: Step) = steps.indices.filter { steps[it] == step }

    @Test
    fun `every bot joins and quits once in each wave`() {
        for (script in scenario.scripts) {
            assertEquals(waveCount, script.steps.count { it == Step.Connect }, script.name)
            assertEquals(waveCount, script.steps.count { it == Step.Quit }, script.name)
            assertEquals(Step.Quit, script.steps.last(), script.name)
        }
    }

    @Test
    fun `all the bots quit together at the end of each wave but the last and the valley is empty`() {
        for (script in scenario.scripts) {
            val quits = script.indexesOf(Step.Quit)
            val connects = script.indexesOf(Step.Connect)
            for (wave in 0..<waveCount - 1) {
                val waveStart = config.settleBefore + period * wave
                assertEquals(waveStart + config.joinWindow + config.stay, script.waitedUntil(quits[wave] - 1), "${script.name}, wave $wave")
                assertTrue(
                    script.steps.subList(quits[wave] + 1, connects[wave + 1]).all { it is Step.WaitUntil || it is Step.Wait },
                    "${script.name}, valley after wave $wave",
                )
                val nextStart = waveStart + period
                assertTrue(script.waitedUntil(connects[wave + 1] - 1) in nextStart..nextStart + config.joinWindow, "${script.name}, wave ${wave + 1}")
            }
        }
    }

    @Test
    fun `the first joins come within the join window after the wait before`() {
        for (script in scenario.scripts) {
            val joinAt = script.waitedUntil(script.steps.indexOf(Step.Connect) - 1)
            assertTrue(joinAt in config.settleBefore..config.settleBefore + config.joinWindow, "${script.name} joins at $joinAt")
        }
    }

    @Test
    fun `the last wave lasts to the end of the chat`() {
        val chatEnd = config.settleBefore + config.duration
        for (script in scenario.scripts) assertEquals(chatEnd, script.waitedUntil(script.steps.lastIndex - 1), script.name)
    }

    @Test
    fun `talkers and occasional bots speak in every wave and the others only read`() {
        for (bot in botsWith(Role.TALKER) + botsWith(Role.OCCASIONAL)) {
            val steps = scriptOf(bot).steps
            val quits = scriptOf(bot).indexesOf(Step.Quit)
            val bounds = listOf(-1) + quits
            for (wave in 0..<waveCount) {
                assertTrue(steps.subList(bounds[wave] + 1, quits[wave]).any { it is Step.Say }, "bot $bot in wave $wave")
            }
        }
        for (bot in botsWith(Role.READER)) assertTrue(scriptOf(bot).steps.none { it is Step.Say }, "reader $bot")
    }

    @Test
    fun `the number of waves follows from the duration`() {
        fun waveCountOf(duration: Duration) = waves(config.copy(duration = duration), Random(1)).scripts.first().steps.count { it == Step.Connect }
        assertEquals(2, waveCountOf(239.seconds), "one second short of the third wave: its join window and 10 s")
        assertEquals(3, waveCountOf(240.seconds))
        assertEquals(5, waveCountOf(520.seconds))
    }

    @Test
    fun `a seed makes the same scenario`() {
        val again = waves(config, Random(1))
        assertEquals(scenario.scripts.map { it.steps }, again.scripts.map { it.steps })
        assertTrue(scenario.scripts.map { it.steps } != waves(config, Random(2)).scripts.map { it.steps })
    }

    @Test
    fun `it needs a finite stay`() {
        assertFailsWith<IllegalArgumentException> { waves(config.copy(stay = Duration.INFINITE), Random(1)) }
    }

    @Test
    fun `it has no private rooms and no notes`() {
        assertFailsWith<IllegalArgumentException> { waves(config.copy(privateShare = 0.2), Random(1)) }
    }

    @Test
    fun `it needs a duration in which two waves fit`() {
        assertFailsWith<IllegalArgumentException> { waves(config.copy(duration = 120.seconds), Random(1)) }
        waves(config.copy(duration = 130.seconds), Random(1))
    }
}
