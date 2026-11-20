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

class TwoWavesTest {
    private val config = LoadConfig(
        users = 50, duration = 200.seconds, joinWindow = 10.seconds, settleBefore = 30.seconds, settleAfter = 30.seconds,
        minGap = 100.milliseconds, maxGap = 150.milliseconds, stay = 60.seconds, away = 40.seconds,
    )
    private val firstWaveEnd = 30.seconds + 10.seconds + 60.seconds
    private val secondWaveStart = firstWaveEnd + 40.seconds
    private val scenario = twoWaves(config, Random(1))

    private fun botsWith(role: Role) = (0 until config.users).filter { config.roleOf(it) == role }
    private fun scriptOf(bot: Int): ClientScript = scenario.scripts.single { it.name == botName(bot) }

    // The time the step at [index] waits until, for a step that is a WaitUntil.
    private fun ClientScript.waitedUntil(index: Int): Duration = (steps[index] as Step.WaitUntil).at

    @Test
    fun `every bot joins twice and quits twice`() {
        for (script in scenario.scripts) {
            assertEquals(2, script.steps.count { it == Step.Connect }, script.name)
            assertEquals(2, script.steps.count { it == Step.Quit }, script.name)
            assertEquals(Step.Quit, script.steps.last(), script.name)
        }
    }

    @Test
    fun `all the bots quit together at the end of the first wave and the valley is empty`() {
        for (script in scenario.scripts) {
            val firstQuit = script.steps.indexOf(Step.Quit)
            assertEquals(firstWaveEnd, script.waitedUntil(firstQuit - 1), script.name)
            val secondConnect = script.steps.lastIndexOf(Step.Connect)
            assertTrue(script.steps.subList(firstQuit + 1, secondConnect).all { it is Step.WaitUntil || it is Step.Wait }, script.name)
            assertTrue(script.waitedUntil(secondConnect - 1) in secondWaveStart..secondWaveStart + config.joinWindow, script.name)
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
    fun `the second wave lasts to the end of the chat`() {
        val chatEnd = config.settleBefore + config.duration
        for (script in scenario.scripts) assertEquals(chatEnd, script.waitedUntil(script.steps.lastIndex - 1), script.name)
    }

    @Test
    fun `talkers and occasional bots speak in both waves and the others only read`() {
        for (bot in botsWith(Role.TALKER) + botsWith(Role.OCCASIONAL)) {
            val steps = scriptOf(bot).steps
            val betweenWaves = steps.indexOf(Step.Quit)
            assertTrue(steps.take(betweenWaves).any { it is Step.Say }, "bot $bot in the first wave")
            assertTrue(steps.drop(betweenWaves).any { it is Step.Say }, "bot $bot in the second wave")
        }
        for (bot in botsWith(Role.READER)) assertTrue(scriptOf(bot).steps.none { it is Step.Say }, "reader $bot")
    }

    @Test
    fun `a seed makes the same scenario`() {
        val again = twoWaves(config, Random(1))
        assertEquals(scenario.scripts.map { it.steps }, again.scripts.map { it.steps })
        assertTrue(scenario.scripts.map { it.steps } != twoWaves(config, Random(2)).scripts.map { it.steps })
    }

    @Test
    fun `it needs a finite stay`() {
        assertFailsWith<IllegalArgumentException> { twoWaves(config.copy(stay = Duration.INFINITE), Random(1)) }
    }

    @Test
    fun `it has no private rooms and no notes`() {
        assertFailsWith<IllegalArgumentException> { twoWaves(config.copy(privateShare = 0.2), Random(1)) }
    }

    @Test
    fun `it needs a duration in which the second wave fits`() {
        assertFailsWith<IllegalArgumentException> { twoWaves(config.copy(duration = 120.seconds), Random(1)) }
        twoWaves(config.copy(duration = 130.seconds), Random(1))
    }
}
