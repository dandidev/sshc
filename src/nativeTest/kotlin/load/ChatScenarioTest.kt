package io.github.dandidev.sshc.load

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val PICKS = 10_000
private const val TOLERANCE = 0.03

class ChatScenarioTest {
    private val config = LoadConfig()
    private val everyone = (0 until config.users).toList()
    private fun scenario(seed: Int = 1) = ChatScenario(config, Random(seed))

    @Test
    fun `every bot joins within the join window`() {
        val times = scenario().joinTimes()
        assertEquals(config.users, times.size)
        assertTrue(times.all { it >= Duration.ZERO && it < config.joinWindow }, times.toString())
        assertTrue(times.toSet().size > 1, "they don't all join at once")
    }

    @Test
    fun `pauses stay between one and five seconds and vary`() {
        val gaps = scenario().let { s -> List(PICKS) { s.nextGap() } }
        assertTrue(gaps.all { it in 1.seconds..5.seconds })
        assertTrue(gaps.min() < 1.5.seconds && gaps.max() > 4.5.seconds)
    }

    @Test
    fun `talkers write about sixty percent and readers never write`() {
        val scenario = scenario()
        val speakers = List(PICKS) { scenario.nextSpeakerOrNull(everyone)!! }
        val talkerShare = speakers.count { config.roleOf(it) == Role.TALKER }.toDouble() / PICKS
        assertTrue(abs(talkerShare - TALKER_MESSAGE_SHARE) < TOLERANCE, "talkers wrote $talkerShare")
        assertTrue(speakers.none { config.roleOf(it) == Role.READER })
        assertEquals(config.talkers + config.occasionals, speakers.toSet().size, "everyone who talks gets a turn")
    }

    @Test
    fun `only present bots speak`() {
        val scenario = scenario()
        val present = listOf(1, 7, 19)
        assertTrue(List(PICKS) { scenario.nextSpeakerOrNull(present) }.all { it in present })
    }

    @Test
    fun `nobody speaks alone or when only readers are present`() {
        assertNull(scenario().nextSpeakerOrNull(listOf(0)))
        assertNull(scenario().nextSpeakerOrNull(listOf(18, 19)))
    }

    @Test
    fun `the same seed makes the same choices`() {
        val first = scenario(7)
        val second = scenario(7)
        assertEquals(first.joinTimes(), second.joinTimes())
        assertEquals(List(10) { first.nextSpeakerOrNull(everyone) }, List(10) { second.nextSpeakerOrNull(everyone) })
    }
}
