package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.LoadConfig
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// A visit shorter than this is not worth the joining.
internal val SHORTEST_VISIT = 10.seconds

// A stay or a time away varies from half to one and a half times the configured one.
private const val SPREAD = 0.5

/** How a visit ends. */
internal enum class Leave { QUIT, VANISH, RESET }

/** One visit of a bot: from [start], when it joins, to [end], when it leaves in the way [leave] says. */
internal data class Visit(val start: Duration, val end: Duration, val leave: Leave)

/**
 * Returns the visits of one bot, the first from [firstJoin]: with no stay in the [config] one that lasts to [chatEnd];
 * otherwise as many as fit, each for about the stay and followed by about the time away, and, after a crash or a reset,
 * the time the server keeps the lost user: until it is over the nick stays taken, and a bot that came back would be given another. Every visit but the last may end in a crash or a reset, at the share the
 * config says; the last ends at [chatEnd] with a quit, so that what the server holds after it can be compared.
 */
internal fun visitsOf(config: LoadConfig, random: Random, firstJoin: Duration, chatEnd: Duration): List<Visit> {
    if (!config.stay.isFinite()) return listOf(Visit(firstJoin, chatEnd, Leave.QUIT))
    val visits = mutableListOf<Visit>()
    var start = firstJoin
    while (true) {
        val end = start + config.stay * (1 - SPREAD + 2 * SPREAD * random.nextDouble())
        if (end + SHORTEST_VISIT >= chatEnd) {
            visits += Visit(start, chatEnd, Leave.QUIT)
            return visits
        }
        val leave = if (random.nextDouble() < config.abrupt) listOf(Leave.VANISH, Leave.RESET).random(random) else Leave.QUIT
        val away = config.away * (1 - SPREAD + 2 * SPREAD * random.nextDouble()) + if (leave == Leave.QUIT) Duration.ZERO else config.serverLostGrace
        visits += Visit(start, end, leave)
        start = end + away
        if (start + SHORTEST_VISIT >= chatEnd) {
            // Too late to come back: the last visit goes on to the end instead, and quits.
            val last = visits.removeLast()
            visits += Visit(last.start, chatEnd, Leave.QUIT)
            return visits
        }
    }
}
