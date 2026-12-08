package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.load.config.LoadConfig
import io.github.dandidev.sshc.load.fault.FaultEvent
import io.github.dandidev.sshc.load.fault.FaultEventKind
import io.github.dandidev.sshc.load.fault.FaultFinding
import io.github.dandidev.sshc.load.model.DeliveryStats
import io.github.dandidev.sshc.load.model.ReceiverGap
import io.github.dandidev.sshc.load.model.LineSample
import io.github.dandidev.sshc.load.model.MissingBreakdown
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class RunReportTest {
    private val noLatency = LatencySummary(0, null, null, null)
    private val cleanDelivery = DeliveryStats(sent = 2, expected = 4, delivered = 4, missing = 0, duplicates = 0, reordered = 0)
    private val summary = RunSummary(
        config = LoadConfig(), joined = 20, failedLogins = 0, firstLoginFailure = null, lostConnections = 0,
        delivery = cleanDelivery, latency = noLatency, ranFor = 1200.seconds, isFinished = true,
    )
    private val row = StatusRow(
        second = 192, botsPresent = 20, bots = 20, messages = 58, messagesPerMinute = 21,
        latency = LatencySummary(21, 2050.microseconds, 4.1.milliseconds, null),
        server = ProcessSample(0.44, 0.3, 25395, openFiles = 25, threads = 4, voluntarySwitchesPerSecond = 312.4, involuntarySwitchesPerSecond = 1.5), generator = ProcessSample(0.6, 0.5, 30000),
    )

    private fun server(files: Int) = ProcessSample(0.0, 0.0, 20480, openFiles = files, threads = 6)

    @Test
    fun `a live line has a value under each heading`() {
        val line = row.toStatusLine()
        assertEquals("03:12  20/20    58    21       2.1     4.1     0.4    0.3       24.8     25     4        312     0.6", line)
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
            summary.copy(delivery = cleanDelivery.copy(refused = 1)),
            summary.copy(resources = ResourceCheck(server(files = 6), server(files = 7))),
        ).forEach { assertFalse(it.isClean, it.toString()) }
    }

    @Test
    fun `the summary tells what the server gave back`() {
        val released = summary.copy(resources = ResourceCheck(server(files = 6), server(files = 6)))
        assertTrue("after the quits: files 6 -> 6" in released.toSummaryText(), released.toSummaryText())
        assertTrue(released.isClean)
        val leaking = summary.copy(resources = ResourceCheck(server(files = 6), server(files = 9)))
        assertTrue("(NOT RELEASED)" in leaking.toSummaryText(), leaking.toSummaryText())
    }

    @Test
    fun `what did not arrive because the bot left is told apart from what is missing`() {
        val text = summary.copy(delivery = cleanDelivery.copy(leftBeforeArrival = 3)).toSummaryText()
        assertTrue("missing 0, not arrived because the bot left 3" in text, text)
        assertTrue(summary.copy(delivery = cleanDelivery.copy(leftBeforeArrival = 3)).isClean)
        assertFalse("not arrived" in summary.toSummaryText())
    }

    @Test
    fun `a run in which the bots come and go tells how many visits there were`() {
        val coming = summary.copy(config = LoadConfig(stay = 30.seconds), visits = 63)
        assertTrue("visits: 63 joins of 20 bots" in coming.toSummaryText(), coming.toSummaryText())
        assertFalse("visits:" in summary.toSummaryText())
    }

    @Test
    fun `the first lost connection is named`() {
        val text = summary.copy(lostConnections = 2, firstLostConnection = "bot-3 at 12 s: the connection was lost").toSummaryText()
        assertTrue("first lost connection: bot-3 at 12 s: the connection was lost" in text, text)
    }

    @Test
    fun `a run with faults is clean when every fault did what its kind allows whatever connections it lost`() {
        val kill = FaultEvent(100.seconds, FaultEventKind.KILLED, 1)
        val passed = FaultFinding(100.seconds, "kill", 1, isPassed = true, detail = "3 bots on it told and back")
        val withFaults = summary.copy(lostConnections = 3, faultEvents = listOf(kill), faults = listOf(passed))
        assertTrue(withFaults.isClean)
        assertTrue("fault at 01:40, kill of node 1: as expected, 3 bots on it told and back" in withFaults.toSummaryText())
        assertFalse(withFaults.copy(faults = listOf(passed.copy(isPassed = false))).isClean)
        // No fault allows a message to come twice or out of order.
        assertFalse(withFaults.copy(delivery = cleanDelivery.copy(duplicates = 1)).isClean, "a duplicate")
        assertFalse(withFaults.copy(delivery = cleanDelivery.copy(reordered = 1)).isClean, "a reordered one")
        val script = toReportScript(withFaults, listOf(row))
        assertTrue("\"faultEvents\":[{\"second\":100.0,\"event\":\"killed\",\"node\":1}]" in script, script)
        assertTrue("\"faults\":[{\"second\":100.0,\"what\":\"kill\",\"node\":1,\"passed\":true,\"detail\":\"3 bots on it told and back\"}]" in script)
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
        val values = valuesOfFirstRow(script)
        assertEquals(REPORT_COLUMNS.map { it.name }, values.keys.toList())
        val server = listOf("generatorCpu", "serverOpenFiles", "serverThreads", "serverWakeups", "serverPreemptions")
        assertEquals(listOf("0.6", "25", "4", "312.4", "1.5"), server.map(values::getValue))
    }

    // The values of the first row by the names of its columns, a list in brackets counting as one value.
    private fun valuesOfFirstRow(script: String): Map<String, String> {
        val text = script.substringAfter("\"rows\":[{").substringBefore("}")
        val pairs = mutableListOf<String>()
        var depth = 0
        var start = 0
        text.forEachIndexed { i, c ->
            when {
                c == '[' -> depth++
                c == ']' -> depth--
                c == ',' && depth == 0 -> { pairs += text.substring(start, i); start = i + 1 }
            }
        }
        return (pairs + text.substring(start)).associate { it.substringBefore(':').removeSurrounding("\"") to it.substringAfter(':') }
    }

    private val diskColumns = listOf("diskWritesPerSecond", "diskWriteMs", "diskFlushesPerSecond", "diskFlushMs", "diskUtil")

    @Test
    fun `the report data has the disk of the second and each node's CPU and memory`() {
        val withDisk = row.copy(
            disk = DiskRow(120.0, 1.5, 40.0, 0.8, 12.3),
            nodes = listOf(ProcessSample(10.0, 5.0, 2048), null, ProcessSample(30.5, 9.0, 4096)),
        )
        val values = valuesOfFirstRow(toReportScript(summary, listOf(withDisk)))
        assertEquals(listOf("120.0", "1.5", "40.0", "0.8", "12.3"), diskColumns.map(values::getValue))
        assertEquals("[10.0,null,30.5]", values["nodeCpu"])
        assertEquals("[2.0,null,4.0]", values["nodeRssMib"])
    }

    @Test
    fun `a second without the disk has nulls for it and a run without nodes has empty lists`() {
        val values = valuesOfFirstRow(toReportScript(summary, listOf(row)))
        assertEquals(List(5) { "null" }, diskColumns.map(values::getValue))
        assertEquals(listOf("[]", "[]"), listOf(values["nodeCpu"], values["nodeRssMib"]))
    }

    private val gap = ReceiverGap(receiver = 30, missing = 312, firstSentAt = 192.seconds, lastSentAt = 1190.seconds, isOneBlock = true)
    private val breakdown = MissingBreakdown(
        byReceiver = listOf(gap, gap.copy(receiver = 3, missing = 40, isOneBlock = false)),
        bySender = mapOf(1 to 90L, 2 to 12L),
        byText = mapOf("Ég a napmelegtől" to 30L),
        byMinute = mapOf(7 to 45L, 8 to 3L),
        lostToAll = 35,
        lostToSome = 98,
    )
    private val withMissing = summary.copy(
        config = LoadConfig(users = 50),
        delivery = cleanDelivery.copy(missing = 352),
        missingBreakdown = breakdown,
        presentAt = mapOf(30 to 41.seconds),
    )

    @Test
    fun `what is missing is told by receiver sender text and minute`() {
        val text = withMissing.toSummaryText()
        assertTrue("missing: 35 messages lost to every receiver, 98 to some" in text, text)
        assertTrue("by receiver (2 of 50, top 5): bot-30 occasional 312 [03:12-19:50, one block, in from 00:41]" in text, text)
        assertTrue("bot-3 talker 40 [03:12-19:50, scattered" in text, text)
        assertTrue("by sender (top 5): bot-1 talker 90; bot-2 talker 12" in text, text)
        assertTrue("by text (top 5): \"Ég a napmelegtől\" 30" in text, text)
        assertTrue("by minute (top 5): 7: 45; 8: 3" in text, text)
    }

    @Test
    fun `the lines that came twice are shown by a few samples`() {
        val text = withMissing.copy(
            duplicateSamples = listOf(
                LineSample(receiver = 30, sender = 1, text = "Ég a napmelegtől", at = 41.seconds),
                LineSample(receiver = 41, sender = 40, text = "hello", at = 70.seconds),
            ),
        ).toSummaryText()
        assertTrue("duplicates, first 2: bot-30 got bot-1's \"Ég a napmelegtől\" at 00:41; bot-41 got bot-40's \"hello\" at 01:10" in text, text)
    }

    @Test
    fun `the scenario that ran is told in the summary and the report data`() {
        val twoWaves = summary.copy(scenario = "waves")
        assertTrue("scenario: waves" in twoWaves.toSummaryText(), twoWaves.toSummaryText())
        val script = toReportScript(twoWaves, listOf(row))
        assertTrue("\"scenario\":\"waves\"" in script, script)
    }

    @Test
    fun `the messages the server refused are told apart from the missing ones`() {
        val refused = summary.copy(delivery = cleanDelivery.copy(refused = 4))
        assertTrue("refused by the server for its message limit: 4" in refused.toSummaryText(), refused.toSummaryText())
        assertTrue("\"refused\":4" in toReportScript(refused, listOf(row)))
        assertTrue("refused by the server" !in summary.toSummaryText())
    }

    @Test
    fun `a run that lost nothing says nothing of who missed`() {
        assertTrue("by receiver" !in summary.toSummaryText())
    }

    @Test
    fun `the report data has what is missing by receiver sender text and minute`() {
        val script = toReportScript(withMissing, listOf(row))
        assertTrue("\"lostToAll\":35" in script && "\"lostToSome\":98" in script, script)
        assertTrue("\"missingByReceiver\":[[30,312,192,1190,true,41],[3,40,192,1190,false,null]]" in script, script)
        assertTrue("\"missingBySender\":[[1,90],[2,12]]" in script, script)
        assertTrue("\"missingByText\":[[\"Ég a napmelegtől\",30]]" in script, script)
        assertTrue("\"missingByMinute\":[[7,45],[8,3]]" in script, script)
    }

    @Test
    fun `a run without private users says nothing of them`() {
        assertTrue("private" !in summary.toSummaryText())
    }
}
