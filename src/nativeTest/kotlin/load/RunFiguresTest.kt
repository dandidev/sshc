package io.github.dandidev.sshc.load

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class RunFiguresTest {
    private val config = LoadConfig(duration = 60.seconds, joinWindow = 10.seconds)
    private val latency = LatencySummary(10, 2.milliseconds, 4.milliseconds, 6.milliseconds)
    private val delivery = DeliveryStats(sent = 2, expected = 4, delivered = 4, missing = 0, duplicates = 0, reordered = 0, extra = 0)
    private val summary = RunSummary(
        config = config, joined = config.users, failedLogins = 0, firstLoginFailure = null, lostConnections = 0,
        delivery = delivery, latency = latency, ranFor = 60.seconds, isFinished = true,
    )

    private fun row(second: Int, cpu: Double, wakeups: Double, files: Int = 25) = StatusRow(
        second = second, botsPresent = 20, bots = 20, messages = 0, messagesPerMinute = 30, latency = latency,
        server = ProcessSample(cpu, cpu / 2, 20480, openFiles = files, threads = 4, voluntarySwitchesPerSecond = wakeups, involuntarySwitchesPerSecond = 1.0),
        generator = ProcessSample(5.0, 5.0, 30000),
    )

    private fun figures(summary: RunSummary, rows: List<StatusRow>) =
        toFiguresText(summary, rows).lines().filter { it.isNotEmpty() }.associate { it.substringBefore(' ') to it.substringAfter(' ').toDouble() }

    @Test
    fun `the means and highest values come from the rows after the joins`() {
        val rows = listOf(row(5, cpu = 90.0, wakeups = 9000.0, files = 99), row(10, cpu = 2.0, wakeups = 100.0), row(20, cpu = 4.0, wakeups = 300.0))

        val figures = figures(summary, rows)

        assertEquals(3.0, figures["serverCpuMean"])
        assertEquals(4.0, figures["serverCpuMax"])
        assertEquals(1.5, figures["serverThreadCpuMean"])
        assertEquals(200.0, figures["serverWakeupsMean"])
        assertEquals(25.0, figures["serverOpenFilesMax"], "the row while joining is left out")
        assertEquals(20.0, figures["serverRssMibMax"])
        assertEquals(5.0, figures["generatorCpuMean"])
        assertEquals(30.0, figures["messagesPerMinuteMean"])
    }

    @Test
    fun `the latency and the verdict are those of the whole run`() {
        val figures = figures(summary, listOf(row(20, cpu = 1.0, wakeups = 1.0)))
        assertEquals(listOf(2.0, 4.0, 6.0), listOf(figures["p50Ms"], figures["p95Ms"], figures["p99Ms"]))
        assertEquals(1.0, figures["clean"])
        assertEquals(0.0, figures(summary.copy(joined = 19), emptyList())["clean"])
    }

    @Test
    fun `what was never measured has no line`() {
        val text = toFiguresText(summary, listOf(row(5, cpu = 1.0, wakeups = 1.0)))
        assertFalse("serverCpuMean" in text, text)
        assertFalse("generatorCpuMean" in text, text)
    }
}
