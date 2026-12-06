package io.github.dandidev.sshc.load

import kotlin.time.DurationUnit

/**
 * The run's figures for comparing runs, one `name value` line each: means and highest values of the server's load
 * over the rows from when every bot had joined, the latency of the whole run, and the verdict (`clean` is 1 or 0).
 * With a disk watched, the means and highest values of its writes and flushes over the same rows.
 *
 * A figure that was never measured has no line. The names are the ones `scripts/compare-runs.sh` puts side by side.
 */
internal fun toFiguresText(summary: RunSummary, rows: List<StatusRow>): String {
    val chatStart = summary.config.settleBefore.inWholeSeconds
    val joined = rows.filter { it.second in chatStart + summary.config.joinWindow.inWholeSeconds..chatStart + summary.config.duration.inWholeSeconds }
    val server = joined.mapNotNull { it.server }
    val disk = joined.mapNotNull { it.disk }
    fun mean(values: List<Double>) = values.takeIf { it.isNotEmpty() }?.average()
    val figures = listOf(
        "clean" to if (summary.isClean) 1.0 else 0.0,
        "missing" to summary.delivery.missing.toDouble(),
        "p50Ms" to summary.latency.p50?.toDouble(DurationUnit.MILLISECONDS),
        "p95Ms" to summary.latency.p95?.toDouble(DurationUnit.MILLISECONDS),
        "p99Ms" to summary.latency.p99?.toDouble(DurationUnit.MILLISECONDS),
        "messagesPerMinuteMean" to mean(joined.map { it.messagesPerMinute.toDouble() }),
        "serverCpuMean" to mean(server.mapNotNull { it.cpuPercent }),
        "serverCpuMax" to server.mapNotNull { it.cpuPercent }.maxOrNull(),
        "serverThreadCpuMean" to mean(server.mapNotNull { it.busiestThreadCpuPercent }),
        "serverThreadCpuMax" to server.mapNotNull { it.busiestThreadCpuPercent }.maxOrNull(),
        "serverWakeupsMean" to mean(server.mapNotNull { it.voluntarySwitchesPerSecond }),
        "serverPreemptionsMean" to mean(server.mapNotNull { it.involuntarySwitchesPerSecond }),
        "serverRssMibMax" to server.maxOfOrNull { it.residentKib / KIB_PER_MIB },
        "serverOpenFilesMax" to server.maxOfOrNull { it.openFiles.toDouble() },
        "serverThreadsMax" to server.maxOfOrNull { it.threads.toDouble() },
        "generatorCpuMean" to mean(joined.mapNotNull { it.generator?.cpuPercent }),
        "diskWritesPerSecondMean" to mean(disk.map { it.writesPerSecond }),
        "diskWriteMsMean" to mean(disk.map { it.writeMillis }),
        "diskWriteMsMax" to disk.maxOfOrNull { it.writeMillis },
        "diskFlushMsMean" to mean(disk.mapNotNull { it.flushMillis }),
        "diskFlushMsMax" to disk.mapNotNull { it.flushMillis }.maxOrNull(),
        "diskUtilMax" to disk.mapNotNull { it.utilPercent }.maxOrNull(),
        "resourcesReleased" to summary.resources?.let { if (it.isReleased) 1.0 else 0.0 },
    )
    return figures.filter { it.second != null }.joinToString("\n", postfix = "\n") { (name, value) -> "$name $value" }
}
