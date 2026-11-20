package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.LoadConfig
import io.github.dandidev.sshc.load.Role
import io.github.dandidev.sshc.load.script.Scenario
import io.github.dandidev.sshc.load.script.scenario
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

// A wave shorter than this after its last join is not worth the joining.
private val SHORTEST_WAVE_TAIL = 10.seconds

/**
 * Returns the scenario of two waves of the same bots, to see whether the server is back to where it was in the valley
 * between them and after the second: each bot joins at a random moment within the join window, talks as its role does,
 * and all of them quit together after the stay; after the time away they join again in the same way, and stay to the
 * end of the run. Private bots and the bots that only read just read, and nobody crashes. Every random choice comes
 * from [random]. Needs a finite stay and a time away in the [config], and no private users and no notes.
 */
internal fun twoWaves(config: LoadConfig, random: Random): Scenario {
    require(config.stay.isFinite()) { "two-waves needs --stay, the length of a wave" }
    require(config.privates == 0 && config.notes == 0.0) { "two-waves has no private rooms and no notes" }
    val firstWaveEnd = config.settleBefore + config.joinWindow + config.stay
    val secondWaveStart = firstWaveEnd + config.away
    val chatEnd = config.settleBefore + config.duration
    require(secondWaveStart + config.joinWindow + SHORTEST_WAVE_TAIL <= chatEnd) {
        "two-waves needs a duration of at least ${secondWaveStart + config.joinWindow + SHORTEST_WAVE_TAIL - config.settleBefore} for this join window, stay and time away"
    }
    val gaps = MeanGaps(config)
    return scenario("two-waves") {
        for (bot in 0 until config.users) {
            client(botName(bot)) {
                val speech = Speech(random)
                val waves = listOf(
                    Visit(config.settleBefore + config.joinWindow * random.nextDouble(), firstWaveEnd, Leave.QUIT),
                    Visit(secondWaveStart + config.joinWindow * random.nextDouble(), chatEnd, Leave.QUIT),
                )
                for (wave in waves) {
                    waitUntil(wave.start)
                    connect()
                    when (config.roleOf(bot)) {
                        Role.TALKER -> chatterUntil(wave.start, wave.end, Rhythm(gaps.talker, random)) { say(speech.nextLine()) }
                        Role.OCCASIONAL -> chatterUntil(wave.start, wave.end, Rhythm(gaps.other, random)) { say(speech.nextLine()) }
                        Role.READER, Role.PRIVATE -> {}
                    }
                    waitUntil(wave.end)
                    quit()
                }
            }
        }
    }
}
