package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.load.client.ClientEvent
import io.github.dandidev.sshc.load.client.FailureKind
import io.github.dandidev.sshc.load.client.LeaveCause
import io.github.dandidev.sshc.load.fault.NodeVisit
import kotlin.time.Duration

private const val SECONDS_IN_A_MINUTE = 60

/**
 * The counts of a run: who joined and when, how many visits, logins that failed and connections that were lost, the
 * first of each, and the latency of what arrived, of the whole run and of the last minute, one slot a second, as the
 * live line shows it, and each bot's visits on the nodes, which the faults are judged by. Chat thread only.
 */
internal class RunTally {
    private val latency = LatencyHistogram()
    private val minuteLatency = List(SECONDS_IN_A_MINUTE) { LatencyHistogram() }
    private val minuteSent = IntArray(SECONDS_IN_A_MINUTE)
    private var slot = 0
    private val presentAt = mutableMapOf<Int, Duration>()
    private val joinedClients = mutableSetOf<Int>()
    private val nodeVisits = mutableListOf<NodeVisit>()
    private val openVisits = mutableMapOf<Int, Int>() // the index in nodeVisits of each bot's visit going on

    /** How many joins there were, a bot that came back counting again. */
    var visits = 0
        private set

    /** How many logins failed, brought no welcome, or could not bring back a client whose connection was lost. */
    var failedLogins = 0
        private set

    /** What the first failed login said, or null if none failed. */
    var firstLoginFailure: String? = null
        private set

    /** How many connections ended by themselves, or didn't close after a quit. */
    var lostConnections = 0
        private set

    /** Who lost the first connection, when and why, or null if none was lost. */
    var firstLostConnection: String? = null
        private set

    /** How many bots joined at least once. */
    val joined: Int get() = joinedClients.size

    /** When each bot last joined, by its number. */
    val joinTimes: Map<Int, Duration> get() = presentAt.toMap()

    /** Each bot's visits on the nodes so far, the one going on to the end. */
    val visitsOnNodes: List<NodeVisit> get() = nodeVisits.toList()

    /** Counts what the bot numbered [number] did, [event], at [now], on the node numbered [node]. */
    fun record(number: Int, event: ClientEvent, now: Duration, node: Int = 1) {
        when (event) {
            is ClientEvent.Joined -> {
                presentAt[number] = now
                joinedClients += number
                visits++
                openVisits[number] = nodeVisits.size
                nodeVisits += NodeVisit(number, node, now)
            }
            is ClientEvent.Said -> minuteSent[slot]++
            is ClientEvent.Failed -> when (event.kind) {
                FailureKind.LOGIN, FailureKind.WELCOME, FailureKind.LOST -> {
                    failedLogins++
                    if (firstLoginFailure == null) firstLoginFailure = event.reason
                }
                FailureKind.QUIT -> loseConnection(event.client, now, event.reason)
            }
            is ClientEvent.Left -> {
                openVisits.remove(number)?.let { nodeVisits[it] = nodeVisits[it].copy(until = now, isLost = event.cause == LeaveCause.LOST) }
                if (event.cause == LeaveCause.LOST) loseConnection(event.client, now, "it ended by itself")
            }
            is ClientEvent.Closed -> {}
        }
    }

    private fun loseConnection(client: String, now: Duration, reason: String) {
        lostConnections++
        if (firstLostConnection == null) firstLostConnection = "$client at ${now.inWholeSeconds} s: $reason"
    }

    /** Counts the [latency] of a message that arrived. */
    fun recordLatency(latency: Duration) {
        this.latency.record(latency)
        minuteLatency[slot].record(latency)
    }

    /** Returns the latency of the whole run. */
    fun latency(): LatencySummary = latency.summarize()

    /** Returns the latency of the last minute. */
    fun lastMinuteLatency(): LatencySummary = LatencyHistogram().apply { minuteLatency.forEach(::addAll) }.summarize()

    /** Returns how many messages were said in the last minute. */
    fun sentInLastMinute(): Int = minuteSent.sum()

    /** Ends this second of the last minute: the next one starts empty, in place of the one a minute ago. */
    fun endSecond() {
        slot = (slot + 1) % SECONDS_IN_A_MINUTE
        minuteSent[slot] = 0
        minuteLatency[slot].reset()
    }
}
