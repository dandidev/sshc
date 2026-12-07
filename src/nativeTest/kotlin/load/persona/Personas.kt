package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.config.LoadConfig
import io.github.dandidev.sshc.load.config.Role
import io.github.dandidev.sshc.load.config.RoleMix
import io.github.dandidev.sshc.load.script.Scenario
import io.github.dandidev.sshc.load.script.ScriptBuilder
import io.github.dandidev.sshc.load.script.scenario
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/** Returns the name of the bot numbered [bot], which is also its user name and, if it is free, its nick. */
internal fun botName(bot: Int): String = "bot-$bot"

/**
 * Returns the scenario of a run as [config] describes it: a bot for each user, with the script of its role: talkers
 * and occasional users say lines in the room, readers only read. With a stay in the config each bot leaves and comes back, in the way [visitsOf] says,
 * and does what its role does in each visit; each leaves for the last time at a random moment of the leave window. Every random choice comes from [random], so a seed makes the same scenario.
 */
internal fun chatScenario(config: LoadConfig, random: Random): Scenario {
    val firstJoins = List(config.users) { config.settleBefore + config.joinWindow * random.nextDouble() }
    val lastLeaves = List(config.users) { config.settleBefore + config.duration - config.leaveWindow * random.nextDouble() }
    val gaps = MeanGaps(config)
    val roles = RoleMix(config.users)
    return scenario("chat") {
        for (bot in 0 until config.users) {
            client(botName(bot)) {
                val speech = Speech(random)
                visitsOf(config, random, firstJoins[bot], lastLeaves[bot]).forEach { visit ->
                    waitUntil(visit.start)
                    connect()
                    when (roles.roleOf(bot)) {
                        Role.READER -> {}
                        Role.TALKER -> chatterUntil(visit.start, visit.end, Rhythm(gaps.talker, random)) { say(speech.nextLine()) }
                        Role.OCCASIONAL -> chatterUntil(visit.start, visit.end, Rhythm(gaps.other, random)) { say(speech.nextLine()) }
                    }
                    waitUntil(visit.end)
                    when (visit.leave) {
                        Leave.QUIT -> quit()
                        Leave.VANISH -> vanish()
                        Leave.RESET -> reset()
                    }
                }
            }
        }
    }
}

// Says [speak] after each gap, from [from] until the next gap would end after [end].
internal fun ScriptBuilder.chatterUntil(from: Duration, end: Duration, rhythm: Rhythm, speak: ScriptBuilder.() -> Unit) {
    var cursor = from
    var gap = rhythm.firstGap()
    while (true) {
        if (cursor + gap > end) return
        wait(gap)
        speak()
        cursor += gap
        gap = rhythm.nextGap()
    }
}

/** The share of the messages that the talkers write together; the occasional users write the rest. */
internal const val TALKER_MESSAGE_SHARE = 0.6

/** The mean time between the messages of one talker and of one of the others, so that together they make the config's rate. */
internal class MeanGaps(config: LoadConfig) {
    /** The messages a second in the room, on average, from the mean of the shortest and longest pause. */
    val messagesPerSecond: Double = 1 / ((config.minGap + config.maxGap) / 2).toDouble(DurationUnit.SECONDS)
    private val roles = RoleMix(config.users)
    private val talkerShare = if (roles.occasionals == 0) 1.0 else TALKER_MESSAGE_SHARE
    val talker: Duration = (roles.talkers / (messagesPerSecond * talkerShare)).seconds
    val other: Duration =
        if (roles.occasionals == 0) Duration.INFINITE else (roles.occasionals / (messagesPerSecond * (1 - TALKER_MESSAGE_SHARE))).seconds
}
