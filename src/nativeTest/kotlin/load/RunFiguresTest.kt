package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.load.config.LoadConfig
import io.github.dandidev.sshc.load.model.DeliveryStats
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class RunFiguresTest {
    private val config = LoadConfig(duration = 60.seconds, joinWindow = 10.seconds, settleBefore = 0.seconds, settleAfter = 0.seconds)
    private val latency = LatencySummary(10, 2.milliseconds, 4.milliseconds, 6.milliseconds)
    private val delivery = DeliveryStats(sent = 2, expected = 4, delivered = 4, missing = 0, duplicates = 0, reordered = 0)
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
    fun `the rows of the waits before and after the chat are left out`() {
        val waiting = summary.copy(config = config.copy(settleBefore = 20.seconds, settleAfter = 20.seconds))
        val rows = listOf(row(5, cpu = 0.0, wakeups = 0.0, files = 6), row(35, cpu = 4.0, wakeups = 100.0), row(90, cpu = 0.0, wakeups = 0.0, files = 6))

        val figures = figures(waiting, rows)

        assertEquals(4.0, figures["serverCpuMean"], "only the second at 35 s is within the chat after the joins")
        assertEquals(25.0, figures["serverOpenFilesMax"])
    }

    @Test
    fun `the latency and the verdict are those of the whole run`() {
        val figures = figures(summary, listOf(row(20, cpu = 1.0, wakeups = 1.0)))
        assertEquals(listOf(2.0, 4.0, 6.0), listOf(figures["p50Ms"], figures["p95Ms"], figures["p99Ms"]))
        assertEquals(1.0, figures["clean"])
        assertEquals(0.0, figures(summary.copy(joined = 19), emptyList())["clean"])
    }

    @Test
    fun `the disk figures are the means and highest values over the rows after the joins`() {
        fun disk(writes: Double, millis: Double, flushMillis: Double?, util: Double) = DiskRow(writes, millis, 1.0, flushMillis, util)
        val rows = listOf(
            row(5, cpu = 1.0, wakeups = 1.0).copy(disk = disk(900.0, 90.0, 90.0, 99.0)),
            row(10, cpu = 1.0, wakeups = 1.0).copy(disk = disk(10.0, 2.0, 1.0, 10.0)),
            row(20, cpu = 1.0, wakeups = 1.0).copy(disk = disk(30.0, 6.0, null, 30.0)),
        )

        val figures = figures(summary, rows)

        assertEquals(20.0, figures["diskWritesPerSecondMean"], "the row while joining is left out")
        assertEquals(4.0, figures["diskWriteMsMean"])
        assertEquals(6.0, figures["diskWriteMsMax"])
        assertEquals(1.0, figures["diskFlushMsMean"], "a second with no flush time is left out of it")
        assertEquals(1.0, figures["diskFlushMsMax"])
        assertEquals(30.0, figures["diskUtilMax"])
    }

    @Test
    fun `a run with no disk watched has no disk lines`() {
        val text = toFiguresText(summary, listOf(row(20, cpu = 1.0, wakeups = 1.0)))
        assertFalse("disk" in text, text)
    }

    @Test
    fun `what was never measured has no line`() {
        val text = toFiguresText(summary, listOf(row(5, cpu = 1.0, wakeups = 1.0)))
        assertFalse("serverCpuMean" in text, text)
        assertFalse("generatorCpuMean" in text, text)
    }
}
