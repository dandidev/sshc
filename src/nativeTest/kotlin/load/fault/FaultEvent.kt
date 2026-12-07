@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.load.fault

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.CLOCK_MONOTONIC
import platform.posix.clock_gettime
import platform.posix.timespec
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/** The file in the report folder where the fault program writes what it did, a [FaultEvent] a line. */
internal const val FAULT_EVENTS_FILE = "faults.jsonl"

/** The file the load generator puts in the report folder when the bots are in, which starts the fault plan. */
internal const val BOTS_IN_FILE = "bots-in"

/** What happened to a node, as the fault program tells it. */
internal enum class FaultEventKind(val word: String) {
    /** The node was started and listens; its process is new. */
    STARTED("started"),

    /** The node was killed at once. */
    KILLED("killed"),

    /** The node was asked to stop and has. */
    STOPPED("stopped"),

    /** The node was frozen. */
    FROZEN("frozen"),

    /** The node, frozen before, runs again. */
    THAWED("thawed"),

    /** The node's process ended without being asked to. */
    EXITED("exited"),

    /** The nodes agree that this node is the leader now. */
    LEADER("leader"),
}

/**
 * One thing that happened to the node numbered [node], of [kind], at [at] on the machine's monotonic clock, which every
 * process reads alike; [pid] is the process of a node that was started, or null.
 */
internal data class FaultEvent(val at: Duration, val kind: FaultEventKind, val node: Int, val pid: Int? = null) {
    /** The event as a line of [FAULT_EVENTS_FILE]: a JSON object. */
    fun toLine(): String = """{"at":${at.inWholeMilliseconds},"event":"${kind.word}","node":$node,"pid":${pid ?: "null"}}"""
}

private val EVENT_LINE = Regex("""\{"at":(\d+),"event":"([a-z]+)","node":(\d+),"pid":(\d+|null)\}""")

/** Returns the event that [line] of [FAULT_EVENTS_FILE] holds, or null if it holds none. */
internal fun faultEventOrNull(line: String): FaultEvent? {
    val (at, word, node, pid) = EVENT_LINE.matchEntire(line.trim())?.destructured ?: return null
    val kind = FaultEventKind.entries.firstOrNull { it.word == word } ?: return null
    return FaultEvent(at.toLong().milliseconds, kind, node.toInt(), pid.toIntOrNull())
}

/** Returns the time on the machine's monotonic clock, the same in every process, unlike a mark of [kotlin.time.TimeSource]. */
internal fun monotonicNow(): Duration = memScoped {
    val now = alloc<timespec>()
    clock_gettime(CLOCK_MONOTONIC, now.ptr)
    now.tv_sec.seconds + now.tv_nsec.nanoseconds
}
