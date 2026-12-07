package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.config.MIN_WRITE_INTERVAL
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class RhythmTest {
    @Test
    fun `gaps vary from half to one and a half times the mean`() {
        val rhythm = Rhythm(mean = 20.seconds, random = Random(1))
        val gaps = List(500) { rhythm.nextGap() }
        assertTrue(gaps.all { it in 10.seconds..30.seconds }, "$gaps")
        assertTrue(gaps.min() < 12.seconds && gaps.max() > 28.seconds, "they use the whole range")
        assertTrue(gaps.map { it.inWholeMilliseconds }.average() in 19_000.0..21_000.0)
    }

    @Test
    fun `the first gap is anywhere from none to the mean`() {
        val rhythm = Rhythm(mean = 20.seconds, random = Random(1))
        val gaps = List(500) { rhythm.firstGap() }
        assertTrue(gaps.all { it in MIN_WRITE_INTERVAL..20.seconds }, "$gaps")
        assertTrue(gaps.min() < 3.seconds && gaps.max() > 18.seconds, "they use the whole range")
    }

    @Test
    fun `no gap is shorter than the server's limit allows`() {
        val rhythm = Rhythm(mean = 1.seconds, random = Random(1))
        assertTrue(List(500) { rhythm.nextGap() }.all { it >= MIN_WRITE_INTERVAL })
    }

    @Test
    fun `the same seed gives the same gaps`() {
        assertEquals(List(20) { Rhythm(20.seconds, Random(7)).nextGap() }.first(), Rhythm(20.seconds, Random(7)).nextGap())
        val first = Rhythm(20.seconds, Random(7)).let { r -> List(20) { r.nextGap() } }
        val second = Rhythm(20.seconds, Random(7)).let { r -> List(20) { r.nextGap() } }
        assertEquals(first, second)
    }
}
