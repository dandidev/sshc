package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.load.config.LoadConfig
import io.github.dandidev.sshc.load.config.RoleMix
import io.github.dandidev.sshc.load.fault.FaultEvent
import io.github.dandidev.sshc.load.fault.FaultFinding
import io.github.dandidev.sshc.load.model.DeliveryStats
import io.github.dandidev.sshc.load.model.LineSample
import io.github.dandidev.sshc.load.model.MissingBreakdown
import io.github.dandidev.sshc.load.persona.DEFAULT_SCENARIO
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.DurationUnit

private const val P50 = 0.5
private const val P95 = 0.95
private const val P99 = 0.99
internal const val KIB_PER_MIB = 1024.0
private const val SECONDS_PER_MINUTE = 60
private const val TENTHS = 10
private const val NO_VALUE = "-"
private const val HEX_DIGITS_OF_A_CONTROL_CHARACTER = 4
private const val LAST_CONTROL_CHARACTER = 0x1f

/** Latency percentiles at one moment. Each is null if there were no samples. */
internal data class LatencySummary(val count: Long, val p50: Duration?, val p95: Duration?, val p99: Duration?)

/** Freezes the current state of the histogram. */
internal fun LatencyHistogram.summarize() =
    LatencySummary(count, percentileOrNull(P50), percentileOrNull(P95), percentileOrNull(P99))

/**
 * One second of a run, as the live line shows it and the report draws it.
 */
internal data class StatusRow(
    /** Seconds since the start. */
    val second: Int,
    val botsPresent: Int,
    val bots: Int,
    /** Messages sent in the room so far. */
    val messages: Long,
    /** Messages sent in the last minute. */
    val messagesPerMinute: Int,
    /** The latency of what arrived in the last minute. */
    val latency: LatencySummary,
    /** The server, as one process or the nodes of a cluster together, or null if it couldn't be read. */
    val server: ProcessSample?,
    /** Each node of the server alone, one for a run on a single node, null for one that couldn't be read. */
    val nodes: List<ProcessSample?> = emptyList(),
    /** The load generator's own process. */
    val generator: ProcessSample?,
    /** The disk of the Raft logs this second, or null if it wasn't watched. */
    val disk: DiskRow? = null,
)

/** All that a finished run found. */
internal data class RunSummary(
    val config: LoadConfig,
    val joined: Int,
    val failedLogins: Int,
    val firstLoginFailure: String?,
    val lostConnections: Int,
    val delivery: DeliveryStats,
    val latency: LatencySummary,
    val ranFor: Duration,
    val isFinished: Boolean,
    val missingBreakdown: MissingBreakdown = MissingBreakdown.NONE,
    val presentAt: Map<Int, Duration> = emptyMap(),
    val resources: ResourceCheck? = null,
    val bots: Int = config.users,
    val visits: Int = 0,
    val firstLostConnection: String? = null,
    val scenario: String = DEFAULT_SCENARIO,
    val duplicateSamples: List<LineSample> = emptyList(),
    /** What each fault the fault program did was found to do to the bots, in the order they came. */
    val faults: List<FaultFinding> = emptyList(),
    /** What the fault program did to the nodes, on the run's clock. */
    val faultEvents: List<FaultEvent> = emptyList(),
) {
    /**
     * Whether every bot got in and stayed, every message reached everyone it should have, once and in order, and the
     * server gave back what the visits took; in a run with faults, whether every bot got in, no message came twice or out
     * of order, and each fault did what its kind allows, which judges the connections and the missing messages around it.
     */
    val isClean: Boolean
        get() = if (faultEvents.isNotEmpty()) {
            joined == bots && delivery.duplicates == 0L && delivery.reordered == 0L && faults.all { it.isPassed }
        } else {
            joined == bots && failedLogins == 0 && lostConnections == 0 && delivery.isClean && resources?.isReleased != false
        }
}

internal const val STATUS_HEADER =
    "time   bots     msgs  msg/min  p50 ms  p95 ms  CPU %  thread %  RSS MiB  files  threads  wake/s  generator CPU %"

/** This second as a line under [STATUS_HEADER]. */
internal fun StatusRow.toStatusLine(): String = listOf(
    clockOf(second) to 7,
    "$botsPresent/$bots" to 9,
    "$messages" to 6,
    "$messagesPerMinute" to 9,
    millisOf(latency.p50) to 8,
    millisOf(latency.p95) to 8,
    tenthsOf(server?.cpuPercent) to 7,
    tenthsOf(server?.busiestThreadCpuPercent) to 10,
    tenthsOf(server?.residentKib?.let { it / KIB_PER_MIB }) to 9,
    wholeOf(server?.openFiles?.toDouble()) to 7,
    wholeOf(server?.threads?.toDouble()) to 9,
    wholeOf(server?.voluntarySwitchesPerSecond) to 8,
    tenthsOf(generator?.cpuPercent) to 0,
).joinToString("") { (text, width) -> text.padEnd(width) }.trimEnd()

/** The run in a few lines, for the end of the live output. */
internal fun RunSummary.toSummaryText(): String = buildString {
    appendLine("result: ${if (isClean) "CLEAN" else "PROBLEMS FOUND"}${if (isFinished) "" else " (stopped early)"}")
    appendLine("scenario: $scenario")
    appendLine("ran for ${clockOf(ranFor.inWholeSeconds.toInt())}, bots joined $joined of $bots, failed logins $failedLogins")
    firstLoginFailure?.let { appendLine("first login failure: $it") }
    if (config.stay.isFinite()) appendLine("visits: $visits joins of $joined bots")
    appendLine("lost connections: $lostConnections")
    firstLostConnection?.let { appendLine("first lost connection: $it") }
    resources?.let { appendLine("after the quits: ${it.toText()}${if (it.isReleased) "" else " (NOT RELEASED)"}") }
    with(delivery) {
        val left = if (leftBeforeArrival > 0) ", not arrived because the bot left $leftBeforeArrival" else ""
        appendLine("messages: sent $sent, deliveries expected $expected, delivered $delivered, missing $missing$left")
        if (refused > 0) appendLine("refused by the server for its message limit: $refused")
        appendLine("duplicates $duplicates, reordered $reordered")
    }
    appendLine("latency: p50 ${millisOf(latency.p50)} ms, p95 ${millisOf(latency.p95)} ms, p99 ${millisOf(latency.p99)} ms")
    for (fault in faults) {
        appendLine("fault at ${clockOf(fault.at.inWholeSeconds.toInt())}, ${fault.what} of node ${fault.node}: ${if (fault.isPassed) "as expected" else "PROBLEM"}, ${fault.detail}")
    }
    missingLines().forEach(::appendLine)
    sampleLine("duplicates", duplicateSamples)?.let(::appendLine)
}

private const val TOP_MISSING = 5

// Who missed what, for a run that lost deliveries: where to look for what they have in common.
private fun RunSummary.missingLines(): List<String> {
    if (delivery.missing == 0L) return emptyList()
    val breakdown = missingBreakdown
    val roles = RoleMix(config.users)
    fun botOf(number: Int) = "bot-$number ${roles.roleOf(number).name.lowercase()}"
    val receivers = breakdown.byReceiver.take(TOP_MISSING).joinToString("; ") { gap ->
        val shape = if (gap.isOneBlock) "one block" else "scattered"
        val present = presentAt[gap.receiver]?.let { ", in from ${clockOf(it.inWholeSeconds.toInt())}" }.orEmpty()
        "${botOf(gap.receiver)} ${gap.missing} [${clockOf(gap.firstSentAt.inWholeSeconds.toInt())}-${clockOf(gap.lastSentAt.inWholeSeconds.toInt())}, $shape$present]"
    }
    return listOf(
        "missing: ${breakdown.lostToAll} messages lost to every receiver, ${breakdown.lostToSome} to some",
        "by receiver (${breakdown.byReceiver.size} of ${config.users}, top $TOP_MISSING): $receivers",
        "by sender (top $TOP_MISSING): " + breakdown.bySender.entries.sortedByDescending { it.value }.take(TOP_MISSING)
            .joinToString("; ") { "${botOf(it.key)} ${it.value}" },
        "by text (top $TOP_MISSING): " + breakdown.byText.entries.sortedByDescending { it.value }.take(TOP_MISSING)
            .joinToString("; ") { "\"${it.key}\" ${it.value}" },
        "by minute (top $TOP_MISSING): " + breakdown.byMinute.entries.sortedByDescending { it.value }.take(TOP_MISSING)
            .joinToString("; ") { "${it.key}: ${it.value}" },
    )
}

/** The data of the report page, as the script `report.html` loads: `window.SSHC_LOAD = {...};`. */
internal fun toReportScript(summary: RunSummary, rows: List<StatusRow>): String = buildString {
    append("window.SSHC_LOAD = {\"summary\":{")
    val roles = RoleMix(summary.config.users)
    with(summary) {
        append(listOf(
            "users" to json(config.users),
            "durationSeconds" to json(config.duration.inWholeSeconds),
            "joinWindowSeconds" to json(config.joinWindow.inWholeSeconds),
            "minGapSeconds" to json(config.minGap.toDouble(DurationUnit.SECONDS)),
            "maxGapSeconds" to json(config.maxGap.toDouble(DurationUnit.SECONDS)),
            "talkers" to json(roles.talkers),
            "occasionals" to json(roles.occasionals),
            "readers" to json(roles.readers),
            "seed" to json(config.seed),
            "scenario" to json(scenario),
            "joined" to json(joined),
            "failedLogins" to json(failedLogins),
            "firstLoginFailure" to json(firstLoginFailure),
            "lostConnections" to json(lostConnections),
            "sent" to json(delivery.sent),
            "expected" to json(delivery.expected),
            "delivered" to json(delivery.delivered),
            "missing" to json(delivery.missing),
            "duplicates" to json(delivery.duplicates),
            "reordered" to json(delivery.reordered),
            "refused" to json(delivery.refused),
            "lostToAll" to json(missingBreakdown.lostToAll),
            "lostToSome" to json(missingBreakdown.lostToSome),
            "missingByReceiver" to missingBreakdown.byReceiver.joinToString(",", "[", "]") { gap ->
                listOf(
                    json(gap.receiver), json(gap.missing), json(gap.firstSentAt.inWholeSeconds), json(gap.lastSentAt.inWholeSeconds),
                    gap.isOneBlock.toString(), json(presentAt[gap.receiver]?.inWholeSeconds),
                ).joinToString(",", "[", "]")
            },
            "missingBySender" to missingBreakdown.bySender.entries.sortedByDescending { it.value }
                .joinToString(",", "[", "]") { "[${json(it.key)},${json(it.value)}]" },
            "missingByText" to missingBreakdown.byText.entries.sortedByDescending { it.value }
                .joinToString(",", "[", "]") { "[${json(it.key)},${json(it.value)}]" },
            "missingByMinute" to missingBreakdown.byMinute.entries.sortedBy { it.key }
                .joinToString(",", "[", "]") { "[${json(it.key)},${json(it.value)}]" },
            "p50Ms" to json(latency.p50?.toDouble(DurationUnit.MILLISECONDS)),
            "p95Ms" to json(latency.p95?.toDouble(DurationUnit.MILLISECONDS)),
            "p99Ms" to json(latency.p99?.toDouble(DurationUnit.MILLISECONDS)),
            "ranForSeconds" to json(ranFor.inWholeSeconds),
            "finished" to isFinished.toString(),
            "clean" to isClean.toString(),
        ).joinToString(",") { (name, value) -> "${json(name)}:$value" })
    }
    append("},\"faultEvents\":[")
    append(summary.faultEvents.joinToString(",") { "{\"second\":${json(it.at.toDouble(DurationUnit.SECONDS))},\"event\":${json(it.kind.word)},\"node\":${json(it.node)}}" })
    append("],\"faults\":[")
    append(
        summary.faults.joinToString(",") {
            "{\"second\":${json(it.at.toDouble(DurationUnit.SECONDS))},\"what\":${json(it.what)},\"node\":${json(it.node)}," +
                "\"passed\":${it.isPassed},\"detail\":${json(it.detail)}}"
        },
    )
    append("],\"rows\":[")
    append(rows.joinToString(",") { row -> REPORT_COLUMNS.joinToString(",", "{", "}") { "${json(it.name)}:${it.valueOf(row)}" } })
    append("]};\n")
}

/** A column of the report's rows: its [name], which the page reads it by, and its value in a row, as JSON. */
internal class ReportColumn(val name: String, val valueOf: (StatusRow) -> String)

private fun column(name: String, valueOf: (StatusRow) -> Double?) = ReportColumn(name) { json(valueOf(it)) }

private fun millis(value: Duration?) = value?.toDouble(DurationUnit.MILLISECONDS)

/** The columns of each row of the report data; a new one is a new entry here and a chart of `report.html` that names it. */
internal val REPORT_COLUMNS: List<ReportColumn> = listOf(
    ReportColumn("second") { json(it.second) },
    ReportColumn("botsPresent") { json(it.botsPresent) },
    ReportColumn("messages") { json(it.messages) },
    ReportColumn("messagesPerMinute") { json(it.messagesPerMinute) },
    column("p50Ms") { millis(it.latency.p50) },
    column("p95Ms") { millis(it.latency.p95) },
    column("serverCpu") { it.server?.cpuPercent },
    column("serverThreadCpu") { it.server?.busiestThreadCpuPercent },
    column("serverRssMib") { it.server?.residentKib?.let { kib -> kib / KIB_PER_MIB } },
    column("generatorCpu") { it.generator?.cpuPercent },
    ReportColumn("serverOpenFiles") { json(it.server?.openFiles) },
    ReportColumn("serverThreads") { json(it.server?.threads) },
    column("serverWakeups") { it.server?.voluntarySwitchesPerSecond },
    column("serverPreemptions") { it.server?.involuntarySwitchesPerSecond },
    column("diskWritesPerSecond") { it.disk?.writesPerSecond },
    column("diskWriteMs") { it.disk?.writeMillis },
    column("diskFlushesPerSecond") { it.disk?.flushesPerSecond },
    column("diskFlushMs") { it.disk?.flushMillis },
    column("diskUtil") { it.disk?.utilPercent },
    ReportColumn("nodeCpu") { row -> row.nodes.joinToString(",", "[", "]") { json(it?.cpuPercent) } },
    ReportColumn("nodeRssMib") { row -> row.nodes.joinToString(",", "[", "]") { json(it?.residentKib?.let { kib -> kib / KIB_PER_MIB }) } },
)

private fun json(value: Int) = value.toString()
private fun json(value: Long) = value.toString()
private fun json(value: Long?) = value?.toString() ?: "null"
private fun json(value: Int?) = value?.toString() ?: "null"
private fun json(value: Double?) = value?.takeIf { it.isFinite() }?.toString() ?: "null"
private fun json(value: String?): String = value?.let { text ->
    buildString {
        append('"')
        for (c in text) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c.code <= LAST_CONTROL_CHARACTER -> append("\\u").append(c.code.toString(16).padStart(HEX_DIGITS_OF_A_CONTROL_CHARACTER, '0'))
            else -> append(c)
        }
        append('"')
    }
} ?: "null"

private fun clockOf(seconds: Int) =
    "${(seconds / SECONDS_PER_MINUTE).toString().padStart(2, '0')}:${(seconds % SECONDS_PER_MINUTE).toString().padStart(2, '0')}"

private fun millisOf(value: Duration?) = tenthsOf(value?.toDouble(DurationUnit.MILLISECONDS))

private fun wholeOf(value: Double?): String = value?.roundToLong()?.toString() ?: NO_VALUE

internal fun tenthsOf(value: Double?): String = value?.let {
    val tenths = (it * TENTHS).roundToLong()
    "${tenths / TENTHS}.${tenths % TENTHS}"
} ?: NO_VALUE

// The first few lines of a kind, as who got whose line when, or null if there are none.
private fun sampleLine(kind: String, samples: List<LineSample>): String? {
    if (samples.isEmpty()) return null
    val shown = samples.joinToString("; ") { sample ->
        "bot-${sample.receiver} got bot-${sample.sender}'s \"${sample.text}\" at ${clockOf(sample.at.inWholeSeconds.toInt())}"
    }
    return "$kind, first ${samples.size}: $shown"
}
