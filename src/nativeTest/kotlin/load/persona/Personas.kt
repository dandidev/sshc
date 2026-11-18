package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.LoadConfig
import io.github.dandidev.sshc.load.Role
import io.github.dandidev.sshc.load.TALKER_MESSAGE_SHARE
import io.github.dandidev.sshc.load.script.Scenario
import io.github.dandidev.sshc.load.script.ScriptBuilder
import io.github.dandidev.sshc.load.script.scenario
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What each of a pair says to open their room: the server shows the room's lines to someone who goes in, so it is known and not counted. */
internal const val OPENING_LINE = "hello"

/** What a note says: the sender is shown it as the room's history when it goes in, so it is known and not counted. */
internal const val NOTE_LINE = "note"

// The server lets a user belong to this many private rooms (MAX_PRIVATE_ROOMS_PER_USER in chat, which the program
// can't see), and each note to someone new opens one.
private const val MAX_NOTE_PARTNERS = 10

// How long after both of a pair have joined they open their room: logins take their time under load.
private val PAIR_OPENING_DELAY = 5.seconds

/** Returns the name of the bot numbered [bot], which is also its user name and, if it is free, its nick. */
internal fun botName(bot: Int): String = "bot-$bot"

/**
 * Returns the scenario of a run as [config] describes it: a bot for each user, with the script of its role: talkers
 * and occasional users say lines in the room, and some of the occasional ones write notes, private bots talk to their
 * partner, readers only read. Every random choice comes from [random], so a seed makes the same scenario.
 */
internal fun chatScenario(config: LoadConfig, random: Random): Scenario {
    val joinTimes = List(config.users) { config.settleBefore + config.joinWindow * random.nextDouble() }
    val chatEnd = config.settleBefore + config.duration
    val gaps = MeanGaps(config)
    val privateBots = (0 until config.users).filter { config.roleOf(it) == Role.PRIVATE }
    return scenario("chat") {
        for (bot in 0 until config.users) {
            client(botName(bot)) {
                waitUntil(joinTimes[bot])
                connect()
                val speech = Speech(random)
                when (config.roleOf(bot)) {
                    Role.READER -> {}
                    Role.TALKER -> chatterUntil(joinTimes[bot], chatEnd, Rhythm(gaps.talker, random)) { say(speech.nextLine()) }
                    Role.OCCASIONAL -> {
                        val noteTargets = if (config.notes > 0) privateBots.shuffled(random).take(MAX_NOTE_PARTNERS) else emptyList()
                        chatterUntil(joinTimes[bot], chatEnd, Rhythm(gaps.other, random)) {
                            if (noteTargets.isNotEmpty() && random.nextDouble() < config.notes) {
                                sayPrivately(botName(noteTargets.random(random)), NOTE_LINE)
                                goToMain()
                            } else {
                                say(speech.nextLine())
                            }
                        }
                    }
                    Role.PRIVATE -> {
                        val partner = botName(checkNotNull(config.partnerOf(bot)))
                        val openAt = maxOf(joinTimes[bot], joinTimes[config.partnerOf(bot)!!]) + PAIR_OPENING_DELAY
                        waitUntil(openAt)
                        sayPrivately(partner, OPENING_LINE)
                        chatterUntil(openAt, chatEnd, Rhythm(gaps.other, random)) { sayPrivately(partner, speech.nextLine()) }
                    }
                }
                waitUntil(chatEnd)
                quit()
            }
        }
    }
}

// Says [speak] after each gap, from [from] until the next gap would end after [end].
private fun ScriptBuilder.chatterUntil(from: Duration, end: Duration, rhythm: Rhythm, speak: ScriptBuilder.() -> Unit) {
    var cursor = from
    while (true) {
        val gap = rhythm.nextGap()
        if (cursor + gap > end) return
        wait(gap)
        speak()
        cursor += gap
    }
}

/** The mean time between the messages of one talker and of one of the others, so that together they make the config's rate. */
private class MeanGaps(config: LoadConfig) {
    private val others = config.occasionals + config.privates
    private val talkerShare = if (others == 0) 1.0 else TALKER_MESSAGE_SHARE
    val talker: Duration = (config.talkers / (config.messagesPerSecond * talkerShare)).seconds
    val other: Duration = if (others == 0) Duration.INFINITE else (others / (config.messagesPerSecond * (1 - TALKER_MESSAGE_SHARE))).seconds
}
