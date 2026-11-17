package io.github.dandidev.sshc.load

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class RunReportTest {
    private val noLatency = LatencySummary(0, null, null, null)
    private val cleanDelivery = DeliveryStats(sent = 2, expected = 4, delivered = 4, missing = 0, duplicates = 0, reordered = 0, extra = 0)
    private val summary = RunSummary(
        config = LoadConfig(), joined = 20, failedLogins = 0, firstLoginFailure = null, lostConnections = 0,
        delivery = cleanDelivery, latency = noLatency, ranFor = 1200.seconds, isFinished = true,
    )
    private val row = StatusRow(
        second = 192, botsPresent = 20, bots = 20, messages = 58, messagesPerMinute = 21,
        latency = LatencySummary(21, 2050.microseconds, 4.1.milliseconds, null),
        server = ProcessSample(0.44, 0.3, 25395), generator = ProcessSample(0.6, 0.5, 30000), conversations = 5,
    )

    @Test
    fun `a live line has a value under each heading`() {
        val line = row.toStatusLine()
        assertEquals("03:12  20/20    58    21       5      2.1     4.1     0.4    0.3       24.8     0.6", line)
        assertEquals(STATUS_HEADER.split(Regex(" {2,}")).size, line.split(Regex(" +")).size)
    }

    @Test
    fun `values not known yet show as a dash`() {
        assertTrue(row.copy(server = null, latency = noLatency).toStatusLine().contains(" -"))
    }

    @Test
    fun `any single fault spoils a clean run`() {
        assertTrue(summary.isClean)
        listOf(
            summary.copy(joined = 19), summary.copy(failedLogins = 1), summary.copy(lostConnections = 1),
            summary.copy(delivery = cleanDelivery.copy(missing = 1)),
            summary.copy(delivery = cleanDelivery.copy(duplicates = 1)),
            summary.copy(delivery = cleanDelivery.copy(reordered = 1)),
        ).forEach { assertFalse(it.isClean, it.toString()) }
    }

    @Test
    fun `a run stopped early says so`() {
        assertTrue(summary.copy(isFinished = false).toSummaryText().startsWith("result: CLEAN (stopped early)"))
    }

    @Test
    fun `the report data escapes text and has a value for each column`() {
        val script = toReportScript(summary.copy(firstLoginFailure = "bad \"key\"\n\\"), listOf(row))
        assertTrue(script.startsWith("window.SSHC_LOAD = {"))
        assertTrue("\"firstLoginFailure\":\"bad \\\"key\\\"\\u000a\\\\\"" in script, script)
        val values = script.substringAfter("\"rows\":[[").substringBefore("]")
        assertEquals(REPORT_ROW_COLUMNS.size, values.split(",").size)
        assertTrue(values.endsWith("0.6,5"), values) // the generator's CPU, then the open private rooms
        assertEquals("conversations", REPORT_ROW_COLUMNS.last())
    }

    @Test
    fun `private messages are counted in the summary and the report data`() {
        val withPairs = summary.copy(
            config = LoadConfig(users = 50, privateShare = 0.2),
            delivery = cleanDelivery.copy(privateSent = 7, privateDelivered = 6, privateExtra = 2),
        )
        assertTrue("private: sent 7, delivered 6, extra 2" in withPairs.toSummaryText(), withPairs.toSummaryText())
        val script = toReportScript(withPairs, listOf(row))
        assertTrue("\"privates\":10" in script, script)
        assertTrue("\"privateSent\":7" in script && "\"privateDelivered\":6" in script && "\"privateExtra\":2" in script, script)
    }

    @Test
    fun `a run without private users says nothing of them`() {
        assertTrue("private" !in summary.toSummaryText())
    }
}
