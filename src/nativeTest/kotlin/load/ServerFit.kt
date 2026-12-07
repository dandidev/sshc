package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.load.config.LoadConfig
import io.github.dandidev.sshc.load.persona.MeanGaps
import io.github.dandidev.sshc.protection.MESSAGES_PER_SECOND
import kotlin.time.DurationUnit

private const val SPARE_CONNECTIONS = 5
private const val COMING_AND_GOING_SLACK_DIVISOR = 4

/** What a run needs of an unmodified server, from what the server allows: its limits of connections and of messages. */
internal object ServerFit {
    /**
     * Returns the server's connection limit for [config]: the bots, room for the people who join, and, if the bots
     * come and go, a quarter more, as the server counts a connection that was ended until it has noticed.
     */
    fun connectionLimitOf(config: LoadConfig): Int =
        config.users + SPARE_CONNECTIONS + if (config.stay.isFinite()) config.users / COMING_AND_GOING_SLACK_DIVISOR else 0

    /** Throws [IllegalArgumentException] if the busiest bot of [config] would send more than the server's message limit. */
    fun checkMessageRate(config: LoadConfig) {
        val gaps = MeanGaps(config)
        val busiest = 1 / minOf(gaps.talker, gaps.other).toDouble(DurationUnit.SECONDS)
        require(busiest <= MESSAGES_PER_SECOND) {
            "a talker would send $busiest messages/s, above the server's limit of $MESSAGES_PER_SECOND"
        }
    }
}
