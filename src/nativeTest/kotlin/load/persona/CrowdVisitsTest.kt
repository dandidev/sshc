package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.LoadConfig
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class CrowdVisitsTest {
    // The run of the task: 300 bots for 3 hours, at most 150 present, visits of 2 to 20 minutes, 20% of the leaves a crash or a reset.
    private val config = LoadConfig(
        users = 300, duration = 180.minutes, joinWindow = 1.minutes, settleBefore = 30.seconds, settleAfter = 30.seconds,
        stay = 20.minutes, away = 30.seconds, abrupt = 0.2, maxPresent = 150,
    )
    private val plan = crowdVisits(config, Random(1))
    private val allVisits = plan.flatten()
    private val chatStart = config.settleBefore
    private val seconds = config.duration.inWholeSeconds.toInt()

    // How many are present at each second of the chat.
    private val present = IntArray(seconds + 1).also { counts ->
        for (visit in allVisits) {
            val from = (visit.start - chatStart).inWholeSeconds.toInt()
            val to = (visit.end - chatStart).inWholeSeconds.toInt()
            for (second in from..<to) counts[second]++
        }
    }

    @Test
    fun `there is a plan for every bot and every bot comes at least once`() {
        assertEquals(config.users, plan.size)
        assertTrue(plan.all { it.isNotEmpty() })
    }

    @Test
    fun `never more than the limit are present`() {
        assertTrue(present.max() <= config.maxPresent, "the most present: ${present.max()}")
    }

    // The crowd at the limit at its peaks, where chance alone would take it over: the limit is kept by the plan.
    @Test
    fun `the limit holds in many runs whose peaks reach it`() {
        val crowded = LoadConfig(users = 100, duration = 60.minutes, joinWindow = 1.minutes, settleBefore = 5.seconds, stay = 10.minutes, away = 20.seconds, maxPresent = 40)
        var mostPresent = 0
        for (seed in 1..30) {
            val counts = IntArray(crowded.duration.inWholeSeconds.toInt() + 1)
            for (visit in crowdVisits(crowded, Random(seed)).flatten()) {
                for (second in (visit.start - crowded.settleBefore).inWholeSeconds.toInt()..<(visit.end - crowded.settleBefore).inWholeSeconds.toInt()) counts[second]++
            }
            mostPresent = maxOf(mostPresent, counts.max())
            assertTrue(counts.max() <= crowded.maxPresent, "seed $seed: ${counts.max()} present")
        }
        assertTrue(mostPresent >= crowded.maxPresent - 2, "the peaks reached the limit in some run: $mostPresent")
    }

    @Test
    fun `the crowd really gets near the limit and also stays well below it`() {
        assertTrue(present.max() >= 100, "the most present: ${present.max()}")
        val middle = present.drop(seconds / 3).take(seconds / 3)
        assertTrue(middle.min() >= 20, "the fewest present in the middle third: ${middle.min()}")
        assertTrue(middle.min() <= 80, "the middle third should have a quiet time: ${middle.min()}")
    }

    @Test
    fun `the room fills at the start and empties at the end`() {
        val firstMinute = present.take(60).average()
        val tenthMinute = present.drop(9 * 60).take(60).average()
        val lastMinute = present.takeLast(60).average()
        assertTrue(firstMinute < tenthMinute, "the first minute $firstMinute, the tenth $tenthMinute")
        assertTrue(lastMinute <= 0.1 * config.maxPresent, "the room is nearly empty in the last minute: $lastMinute")
        assertTrue(present.drop(seconds - 15 * 60).take(60).average() > lastMinute, "it is emptying through the last 15 minutes")
        assertTrue(allVisits.none { (it.start - chatStart).inWholeSeconds > seconds - 10 }, "nobody joins in the last 10 seconds")
    }

    @Test
    fun `a visit lasts from the tenth of the longest to the longest or until the end of the run`() {
        val shortest = config.stay / 10
        for (visit in allVisits) {
            val length = visit.end - visit.start
            val isCutByTheEnd = visit.end == config.settleBefore + config.duration
            assertTrue(length <= config.stay, "a visit of $length")
            assertTrue(length >= shortest || isCutByTheEnd, "a visit of $length")
        }
    }

    @Test
    fun `most visits are short and some are long`() {
        val lengths = allVisits.map { (it.end - it.start).inWholeSeconds }
        assertTrue(lengths.average() < 10 * 60, "the average visit ${lengths.average()} s")
        assertTrue(lengths.count { it > 15 * 60 } > 0, "some visits are long")
    }

    @Test
    fun `the visits of one bot do not overlap and leave at least the time away between them`() {
        for ((bot, visits) in plan.withIndex()) {
            for ((before, after) in visits.zipWithNext()) {
                val gap = after.start - before.end
                val needed = config.away + if (before.leave == Leave.QUIT) 0.seconds else config.serverLostGrace
                assertTrue(gap >= needed, "bot $bot: $gap between a visit that left by ${before.leave} and the next, needed $needed")
            }
        }
    }

    @Test
    fun `about the share of the leaves that the config asks for are crashes or resets and the last leave of a bot is a quit`() {
        val inTheMiddle = plan.flatMap { it.dropLast(1) }
        val share = inTheMiddle.count { it.leave != Leave.QUIT }.toDouble() / inTheMiddle.size
        assertTrue(share in 0.1..0.3, "the share of abrupt leaves $share")
        assertTrue(plan.all { it.last().leave == Leave.QUIT })
    }

    @Test
    fun `users come as often as they usually do some many times and some few`() {
        val counts = plan.map { it.size }
        assertTrue(counts.max() >= 3 * counts.min(), "the most visits ${counts.max()}, the fewest ${counts.min()}")
        assertTrue(counts.average() > 5, "visits for each bot on average ${counts.average()}")
    }

    @Test
    fun `a seed makes the same plan and another seed another`() {
        assertEquals(plan, crowdVisits(config, Random(1)))
        assertTrue(plan != crowdVisits(config, Random(2)))
    }

    @Test
    fun `a short run has the same shape with a smaller crowd`() {
        val small = LoadConfig(users = 30, duration = 120.seconds, joinWindow = 5.seconds, settleBefore = 5.seconds, stay = 30.seconds, away = 5.seconds, maxPresent = 12)
        val visits = crowdVisits(small, Random(1))
        val counts = IntArray(small.duration.inWholeSeconds.toInt() + 1)
        for (visit in visits.flatten()) {
            for (second in (visit.start - small.settleBefore).inWholeSeconds.toInt()..<(visit.end - small.settleBefore).inWholeSeconds.toInt()) counts[second]++
        }
        assertTrue(counts.max() <= 12, "the most present ${counts.max()}")
        assertTrue(visits.all { it.isNotEmpty() })
    }
}
