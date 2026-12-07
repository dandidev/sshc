package io.github.dandidev.sshc.load.config

// The bots spread over loopback addresses, as the server limits each address: 127.0.0.1 is left to the people who join.
private const val LOOPBACK_PREFIX = "127.0.0."
private const val FIRST_BOT_HOST = 2
private const val LAST_LOOPBACK_HOST = 254

/** The most bots that connect from one address. */
internal const val BOTS_PER_SOURCE = 16

/** The most bots a run can have, as many as the loopback addresses for bots hold. */
internal const val MAX_BOTS = BOTS_PER_SOURCE * (LAST_LOOPBACK_HOST - FIRST_BOT_HOST + 1)

/** Returns the address the bot numbered [bot] connects from. */
internal fun botSourceOf(bot: Int): String = "$LOOPBACK_PREFIX${FIRST_BOT_HOST + bot / BOTS_PER_SOURCE}"
