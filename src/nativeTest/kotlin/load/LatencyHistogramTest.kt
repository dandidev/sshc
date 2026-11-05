package io.github.dandidev.sshc.load

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds

private const val ALLOWED_OVERSTATEMENT = 1.1

class LatencyHistogramTest {
    private fun assertAbout(expected: Duration, actual: Duration?) {
        assertNotNull(actual)
        assertTrue(actual >= expected, "$actual is below $expected")
        assertTrue(actual <= expected * ALLOWED_OVERSTATEMENT, "$actual is far above $expected")
    }

    @Test
    fun `an empty histogram has no percentiles`() {
        assertNull(LatencyHistogram().percentileOrNull(0.5))
    }

    @Test
    fun `percentiles come close to the true values and never below them`() {
        val histogram = LatencyHistogram()
        (1..1000).shuffled().forEach { histogram.record(it.milliseconds) }
        assertEquals(1000, histogram.count)
        assertAbout(500.milliseconds, histogram.percentileOrNull(0.5))
        assertAbout(950.milliseconds, histogram.percentileOrNull(0.95))
        assertAbout(990.milliseconds, histogram.percentileOrNull(0.99))
        assertAbout(1000.milliseconds, histogram.percentileOrNull(1.0))
    }

    @Test
    fun `a zero latency and a huge one both have a place`() {
        val histogram = LatencyHistogram()
        histogram.record(Duration.ZERO)
        histogram.record(1000.hours)
        assertEquals(2, histogram.count)
        assertNotNull(histogram.percentileOrNull(1.0))
    }

    @Test
    fun `a reset forgets every sample`() {
        val histogram = LatencyHistogram()
        histogram.record(5.milliseconds)
        histogram.reset()
        assertEquals(0, histogram.count)
        assertNull(histogram.percentileOrNull(0.5))
    }

    @Test
    fun `two periods added together read as one`() {
        val first = LatencyHistogram().apply { (1..500).forEach { record(it.milliseconds) } }
        val second = LatencyHistogram().apply { (501..1000).forEach { record(it.milliseconds) } }
        first.addAll(second)
        assertEquals(1000, first.count)
        assertAbout(950.milliseconds, first.percentileOrNull(0.95))
    }
}
