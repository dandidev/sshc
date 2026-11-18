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
        assertTrue(times.all { it >= config.settleBefore && it < config.settleBefore + config.joinWindow }, times.toString())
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

    // Fifty users, ten of them talking only privately, in the pairs the config makes.
    private val withPairs = LoadConfig(users = 50, privateShare = 0.2)
    private val everyoneWithPairs = (0 until withPairs.users).toList()
    private val privates = everyoneWithPairs.filter { withPairs.roleOf(it) == Role.PRIVATE }

    @Test
    fun `private users write as often as the occasional ones and readers still never write`() {
        val scenario = ChatScenario(withPairs, Random(1))
        val speakers = List(PICKS) { scenario.nextSpeakerOrNull(everyoneWithPairs)!! }
        val privateShare = speakers.count { withPairs.roleOf(it) == Role.PRIVATE }.toDouble() / PICKS
        val expected = (1 - TALKER_MESSAGE_SHARE) * withPairs.privates / (withPairs.privates + withPairs.occasionals)
        assertTrue(abs(privateShare - expected) < TOLERANCE, "private users wrote $privateShare, expected about $expected")
        assertTrue(speakers.none { withPairs.roleOf(it) == Role.READER })
        assertEquals(privates.toSet(), speakers.filter { withPairs.roleOf(it) == Role.PRIVATE }.toSet(), "each private user gets a turn")
    }

    @Test
    fun `a private user does not speak while its partner is absent`() {
        val scenario = ChatScenario(withPairs, Random(1))
        val lonely = privates.first()
        val present = everyoneWithPairs - withPairs.partnerOf(lonely)!!
        val speakers = List(PICKS) { scenario.nextSpeakerOrNull(present)!! }
        assertTrue(lonely !in speakers, "spoke to nobody")
        assertTrue(speakers.any { withPairs.roleOf(it) == Role.PRIVATE }, "the other private users still speak")
    }

    @Test
    fun `private users who are not each other's partners do not speak to each other`() {
        val scenario = ChatScenario(withPairs, Random(1))
        val notPartners = listOf(privates[0], privates[2])
        assertNull(scenario.nextSpeakerOrNull(notPartners))
        assertEquals(setOf(privates[0], privates[1]), List(PICKS) { scenario.nextSpeakerOrNull(listOf(privates[0], privates[1])) }.toSet())
    }

    @Test
    fun `someone who may not write now is not picked and the others still are`() {
        val scenario = scenario()
        val speakers = List(PICKS) { scenario.nextSpeakerOrNull(everyone) { it != 1 && it != 5 }!! }
        assertTrue(1 !in speakers && 5 !in speakers)
        assertTrue(0 in speakers && 2 in speakers)
    }

    @Test
    fun `when nobody of the group drawn may write the other group does`() {
        val scenario = scenario()
        val speakers = List(PICKS) { scenario.nextSpeakerOrNull(everyone) { config.roleOf(it) == Role.TALKER }!! }
        assertTrue(speakers.all { config.roleOf(it) == Role.TALKER })
    }

    @Test
    fun `nobody speaks when nobody may`() {
        assertNull(scenario().nextSpeakerOrNull(everyone) { false })
    }

    @Test
    fun `the same seed makes the same choices`() {
        val first = scenario(7)
        val second = scenario(7)
        assertEquals(first.joinTimes(), second.joinTimes())
        assertEquals(List(10) { first.nextSpeakerOrNull(everyone) }, List(10) { second.nextSpeakerOrNull(everyone) })
    }

    // Fifty users, half of them private, and half of an occasional user's messages are notes.
    private val withNotes = LoadConfig(users = 50, privateShare = 0.5, notes = 0.5)
    private val everyoneWithNotes = (0 until withNotes.users).toList()
    private val notePrivates = everyoneWithNotes.filter { withNotes.roleOf(it) == Role.PRIVATE }

    @Test
    fun `without notes no message is a note and the choices stay as they were`() {
        val scenario = scenario()
        assertTrue(List(PICKS) { scenario.isNextNote() }.none { it })
        val first = scenario(7)
        val second = scenario(7)
        List(10) { second.isNextNote() }
        assertEquals(List(10) { first.nextSpeakerOrNull(everyone) }, List(10) { second.nextSpeakerOrNull(everyone) })
    }

    @Test
    fun `about the share of the messages of the occasional users is a note`() {
        val scenario = ChatScenario(withNotes, Random(1))
        val share = List(PICKS) { scenario.isNextNote() }.count { it }.toDouble() / PICKS
        assertTrue(abs(share - withNotes.notes) < TOLERANCE, "notes were $share")
    }

    @Test
    fun `a note goes to a private user who is present and to nobody if none is`() {
        val scenario = ChatScenario(withNotes, Random(1))
        val present = everyoneWithNotes - notePrivates.drop(3).toSet()
        val targets = List(PICKS) { scenario.noteTargetOrNull(present, emptySet())!! }
        assertEquals(notePrivates.take(3).toSet(), targets.toSet())
        assertNull(scenario.noteTargetOrNull(everyoneWithNotes - notePrivates.toSet(), emptySet()))
    }

    @Test
    fun `someone who has written to ten users writes only to those again`() {
        val scenario = ChatScenario(withNotes, Random(1))
        val writtenTo = notePrivates.take(10).toSet()
        assertEquals(writtenTo, List(PICKS) { scenario.noteTargetOrNull(everyoneWithNotes, writtenTo)!! }.toSet())
        val nine = notePrivates.take(9).toSet()
        assertTrue(List(PICKS) { scenario.noteTargetOrNull(everyoneWithNotes, nine)!! }.any { it !in nine }, "a tenth room is still allowed")
    }
}
