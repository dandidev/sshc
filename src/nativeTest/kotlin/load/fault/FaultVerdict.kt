package io.github.dandidev.sshc.load.fault

import io.github.dandidev.sshc.cluster.DEFAULT_SILENCE
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How soon the bots of a node that went away must be told: their connection ends. */
internal val TOLD_WITHIN = 10.seconds

/**
 * One visit of the bot numbered [bot] on the node numbered [node]: from [from] to [until], or to the end of the run if
 * that is null, ended by a lost connection if [isLost].
 */
internal data class NodeVisit(val bot: Int, val node: Int, val from: Duration, val until: Duration? = null, val isLost: Boolean = false)

/** What a fault did to the bots, as [FaultVerdict.judge] found it: [isPassed] if as its kind expects, and [detail] says what. */
internal data class FaultFinding(val at: Duration, val what: String, val node: Int, val isPassed: Boolean, val detail: String)

/**
 * The messages sent between two times, of the senders a test picks, that someone still in the room has not got: the
 * delivery ledger's answer, for the verdicts.
 */
internal typealias MissingBetween = (from: Duration, until: Duration, isCounted: (sender: Int) -> Boolean) -> Long

/** A fault the run saw, of the kind that says what the bots should have seen of it; the times are the run's own. */
internal sealed interface FaultVerdict {
    /** When the fault began. */
    val at: Duration

    /** The node it was done to. */
    val node: Int

    /** Returns what the bots of [visits] saw of the fault, with [missingBetween] for what they didn't get. */
    fun judge(visits: List<NodeVisit>, missingBetween: MissingBetween): FaultFinding

    /**
     * The node went away at [at], killed, stopped, or frozen for longer than the cluster's silence, and could tell its
     * bots from [toldFrom]: each of them must be told within [TOLD_WITHIN] and log in again, and the bots on the other
     * nodes must lose nothing, no connection and no message of the senders that stayed, meanwhile.
     */
    data class NodeLost(override val at: Duration, override val node: Int, val toldFrom: Duration, val what: String) : FaultVerdict {
        override fun judge(visits: List<NodeVisit>, missingBetween: MissingBetween): FaultFinding {
            val until = toldFrom + TOLD_WITHIN
            val onNode = visits.filter { it.node == node && it.from <= at && (it.until ?: Duration.INFINITE) > at }
            val bots = onNode.map { it.bot }.toSet()
            val untold = onNode.filter { !it.isLost || it.until == null || it.until > until }.map { it.bot }
            val notBack = bots.filter { bot -> visits.none { it.bot == bot && it.from > at } }
            val othersLost = visits.filter { it.node != node && it.isLost && it.until != null && it.until in at..until }.map { it.bot }
            val missing = missingBetween(at, until) { it !in bots }
            val problems = listOfNotNull(
                untold.takeIf { it.isNotEmpty() }?.let { "not told within ${TOLD_WITHIN}: ${botsText(it)}" },
                notBack.takeIf { it.isNotEmpty() }?.let { "not back: ${botsText(it)}" },
                othersLost.takeIf { it.isNotEmpty() }?.let { "lost on other nodes: ${botsText(it)}" },
                "$missing messages missing".takeIf { missing > 0 },
            )
            val detail = problems.joinToString("; ").ifEmpty { "${bots.size} bots on it told and back; the others lost nothing" }
            return FaultFinding(at, what, node, problems.isEmpty(), detail)
        }
    }

    /** The node was frozen from [at] to [until], shorter than the cluster's silence: nobody may lose anything. */
    data class NothingLost(override val at: Duration, override val node: Int, val until: Duration, val what: String) : FaultVerdict {
        override fun judge(visits: List<NodeVisit>, missingBetween: MissingBetween): FaultFinding {
            val end = until + TOLD_WITHIN
            val lost = visits.filter { it.isLost && it.until != null && it.until in at..end }.map { it.bot }
            val missing = missingBetween(at, end) { true }
            val problems = listOfNotNull(
                lost.takeIf { it.isNotEmpty() }?.let { "lost: ${botsText(it)}" },
                "$missing messages missing".takeIf { missing > 0 },
            )
            return FaultFinding(at, what, node, problems.isEmpty(), problems.joinToString("; ").ifEmpty { "nobody lost anything" })
        }
    }

    /** The node's process ended at [at] without being asked to, which is never right. */
    data class Crashed(override val at: Duration, override val node: Int) : FaultVerdict {
        override fun judge(visits: List<NodeVisit>, missingBetween: MissingBetween): FaultFinding =
            FaultFinding(at, "ended by itself", node, isPassed = false, detail = "its log tells why")
    }
}

/**
 * Returns the faults that [events] tell, each of the kind its effect is judged by: a kill or a stop loses the node, a
 * freeze loses it only if it lasts the cluster's [silence] or longer, after which the node may end by itself, as one
 * that was cut off; any other end of a node by itself is a crash.
 */
internal fun faultVerdictsOf(events: List<FaultEvent>, silence: Duration = DEFAULT_SILENCE): List<FaultVerdict> {
    val verdicts = mutableListOf<FaultVerdict>()
    val cutOffUntil = mutableMapOf<Int, Duration>() // a node thawed after a long freeze may end by itself until then
    for ((index, event) in events.withIndex()) {
        when (event.kind) {
            FaultEventKind.KILLED -> verdicts += FaultVerdict.NodeLost(event.at, event.node, event.at, "kill")
            FaultEventKind.STOPPED -> verdicts += FaultVerdict.NodeLost(event.at, event.node, event.at, "stop")
            FaultEventKind.FROZEN -> {
                val thawed = events.drop(index + 1).firstOrNull { it.node == event.node && it.kind == FaultEventKind.THAWED } ?: continue
                val frozenFor = thawed.at - event.at
                val what = "freeze ${frozenFor.inWholeSeconds} s"
                verdicts += if (frozenFor < silence) {
                    FaultVerdict.NothingLost(event.at, event.node, thawed.at, what)
                } else {
                    cutOffUntil[event.node] = thawed.at + silence * 2
                    FaultVerdict.NodeLost(event.at, event.node, thawed.at, what)
                }
            }
            FaultEventKind.EXITED -> if (event.at > (cutOffUntil[event.node] ?: Duration.ZERO)) verdicts += FaultVerdict.Crashed(event.at, event.node)
            FaultEventKind.STARTED, FaultEventKind.THAWED, FaultEventKind.LEADER -> {}
        }
    }
    return verdicts
}

private fun botsText(bots: List<Int>) = bots.distinct().sorted().joinToString(", ") { "bot-$it" }
