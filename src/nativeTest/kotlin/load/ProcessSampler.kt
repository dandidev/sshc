@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.load

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.toKString
import kotlinx.cinterop.ByteVar
import platform.posix.closedir
import platform.posix.fclose
import platform.posix.fgets
import platform.posix.fopen
import platform.posix.opendir
import platform.posix.readdir
import kotlin.time.Duration
import kotlin.time.DurationUnit

private const val LINE_BYTES = 1024
private const val RESIDENT_MEMORY_FIELD = "VmRSS:"
private const val VOLUNTARY_SWITCHES_FIELD = "voluntary_ctxt_switches:"
private const val INVOLUNTARY_SWITCHES_FIELD = "nonvoluntary_ctxt_switches:"
private const val STAT_FIELDS_START = 3 // the fields after the name in parentheses start at field 3
private const val USER_TIME_FIELD = 14
private const val SYSTEM_TIME_FIELD = 15
private const val PERCENT = 100.0

/**
 * One moment of a process. The CPU shares are null in the first sample, which has nothing to compare to.
 *
 * @property cpuPercent the CPU the whole process used since the last sample, where 100 is one core.
 * @property busiestThreadCpuPercent the same for its busiest thread: for the server normally the reactor,
 * which can be full while the process looks idle on a machine with many cores.
 * @property residentKib the memory the process holds, in KiB.
 * @property openFiles how many files and sockets the process has open: about one per connection, plus a few.
 * @property threads how many threads the process has.
 * @property voluntarySwitchesPerSecond how often its threads gave up the CPU by themselves, to wait, per second: for
 * the reactor this is how often it went to sleep and was woken, so a loop that wakes without need shows here.
 * @property involuntarySwitchesPerSecond how often the kernel took the CPU from its threads, per second: high when
 * the process wants more CPU than it has.
 */
internal data class ProcessSample(
    val cpuPercent: Double?,
    val busiestThreadCpuPercent: Double?,
    val residentKib: Long,
    val openFiles: Int = 0,
    val threads: Int = 0,
    val voluntarySwitchesPerSecond: Double? = null,
    val involuntarySwitchesPerSecond: Double? = null,
)

private data class ThreadFigures(val ticks: Long, val voluntarySwitches: Long, val involuntarySwitches: Long)

/**
 * Measures a running process's CPU and memory from the kernel's `/proc` files.
 *
 * The load run shows these numbers live beside the chat's own, so it reads them itself rather than
 * merging the output of another program. [procRoot] lets tests use files of their own.
 *
 * @param ticksPerSecond the kernel's clock ticks per second, in which CPU time is counted (`_SC_CLK_TCK`).
 */
internal class ProcessSampler(private val pid: Int, private val ticksPerSecond: Long, private val procRoot: String = "/proc") {
    private var lastAt: Duration? = null
    private var lastTicks = 0L
    private var lastThreadTicks = emptyMap<String, Long>()
    private var lastVoluntarySwitches = 0L
    private var lastInvoluntarySwitches = 0L

    /** The process at time [now], compared to the previous call, or null if it has ended. */
    fun sampleOrNull(now: Duration): ProcessSample? {
        val ticks = readTextOrNull("$procRoot/$pid/stat")?.let(::cpuTicksOrNull) ?: return null
        val resident = readTextOrNull("$procRoot/$pid/status")?.let(::residentKibOrNull) ?: return null
        val threadIds = entriesOf("$procRoot/$pid/task")
        val figures = threadIds.mapNotNull { tid -> figuresOrNull(tid)?.let { tid to it } }.toMap()
        val threadTicks = figures.mapValues { it.value.ticks }
        val voluntarySwitches = figures.values.sumOf { it.voluntarySwitches }
        val involuntarySwitches = figures.values.sumOf { it.involuntarySwitches }

        val elapsed = lastAt?.let { now - it }?.toDouble(DurationUnit.SECONDS)?.takeIf { it > 0 }
        val sample = ProcessSample(
            cpuPercent = elapsed?.let { percentOf(ticks - lastTicks, it) },
            busiestThreadCpuPercent = elapsed?.let { seconds ->
                threadTicks.maxOfOrNull { (tid, used) -> percentOf(used - (lastThreadTicks[tid] ?: used), seconds) }
            },
            residentKib = resident,
            openFiles = entriesOf("$procRoot/$pid/fd").size,
            threads = threadIds.size,
            voluntarySwitchesPerSecond = elapsed?.let { (voluntarySwitches - lastVoluntarySwitches) / it },
            involuntarySwitchesPerSecond = elapsed?.let { (involuntarySwitches - lastInvoluntarySwitches) / it },
        )
        lastAt = now
        lastVoluntarySwitches = voluntarySwitches
        lastInvoluntarySwitches = involuntarySwitches
        lastTicks = ticks
        lastThreadTicks = threadTicks
        return sample
    }

    private fun percentOf(ticks: Long, seconds: Double) = ticks.toDouble() / ticksPerSecond / seconds * PERCENT

    private fun figuresOrNull(tid: String): ThreadFigures? {
        val ticks = readTextOrNull("$procRoot/$pid/task/$tid/stat")?.let(::cpuTicksOrNull) ?: return null
        val status = readTextOrNull("$procRoot/$pid/task/$tid/status").orEmpty()
        return ThreadFigures(
            ticks,
            numberAfter(status, VOLUNTARY_SWITCHES_FIELD),
            numberAfter(status, INVOLUNTARY_SWITCHES_FIELD),
        )
    }

    private fun entriesOf(path: String): List<String> {
        val directory = opendir(path) ?: return emptyList()
        try {
            return generateSequence { readdir(directory)?.pointed?.d_name?.toKString() }
                .filter { it != "." && it != ".." }
                .toList()
        } finally {
            closedir(directory)
        }
    }
}

// The process name in parentheses may hold spaces and parentheses, so the fields count from the last ')'.
private fun cpuTicksOrNull(stat: String): Long? {
    val fields = stat.substringAfterLast(')').trim().split(' ')
    val user = fields.getOrNull(USER_TIME_FIELD - STAT_FIELDS_START)?.toLongOrNull() ?: return null
    val system = fields.getOrNull(SYSTEM_TIME_FIELD - STAT_FIELDS_START)?.toLongOrNull() ?: return null
    return user + system
}

private fun numberAfter(status: String, field: String): Long = status.lineSequence()
    .firstOrNull { it.startsWith(field) }
    ?.removePrefix(field)?.trim()?.toLongOrNull() ?: 0L

private fun residentKibOrNull(status: String): Long? = status.lineSequence()
    .firstOrNull { it.startsWith(RESIDENT_MEMORY_FIELD) }
    ?.removePrefix(RESIDENT_MEMORY_FIELD)?.trim()?.substringBefore(' ')?.toLongOrNull()

internal fun readTextOrNull(path: String): String? {
    val file = fopen(path, "r") ?: return null
    try {
        return memScoped {
            val line = allocArray<ByteVar>(LINE_BYTES)
            buildString { while (fgets(line, LINE_BYTES, file) != null) append(line.toKString()) }
        }
    } finally {
        fclose(file)
    }
}
