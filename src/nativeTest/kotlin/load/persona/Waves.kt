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
 * Returns the scenario of waves of the same bots, to see whether the server is back to where it was in each valley
 * between them and after the last wave: each bot joins at a random moment within the join window, talks as its role
 * does, and all of them quit together after the stay; after the time away they join again in the same way. A wave
 * with its valley takes the join window, the stay and the time away, and as many of them start as leave the last
 * one at least [SHORTEST_WAVE_TAIL] after its join window; the last wave goes on to the end of the run. Private bots
 * and the bots that only read just read, and nobody crashes. Every random choice comes from [random]. Needs a finite
 * stay and a duration for at least two waves in the [config], and no private users and no notes.
 */
internal fun waves(config: LoadConfig, random: Random): Scenario {
    require(config.stay.isFinite()) { "waves needs --stay, the length of a wave" }
    require(config.privates == 0 && config.notes == 0.0) { "waves has no private rooms and no notes" }
    val period = config.joinWindow + config.stay + config.away
    val chatEnd = config.settleBefore + config.duration
    val lastWave = ((config.duration - config.joinWindow - SHORTEST_WAVE_TAIL) / period).toInt()
    require(lastWave >= 1) { "waves needs a duration of at least ${period + config.joinWindow + SHORTEST_WAVE_TAIL} for this join window, stay and time away" }
    val gaps = MeanGaps(config)
    return scenario("waves") {
        for (bot in 0 until config.users) {
            client(botName(bot)) {
                val speech = Speech(random)
                for (wave in 0..lastWave) {
                    val windowStart = config.settleBefore + period * wave
                    val joinAt = windowStart + config.joinWindow * random.nextDouble()
                    val quitAt = if (wave == lastWave) chatEnd else windowStart + config.joinWindow + config.stay
                    waitUntil(joinAt)
                    connect()
                    when (config.roleOf(bot)) {
                        Role.TALKER -> chatterUntil(joinAt, quitAt, Rhythm(gaps.talker, random)) { say(speech.nextLine()) }
                        Role.OCCASIONAL -> chatterUntil(joinAt, quitAt, Rhythm(gaps.other, random)) { say(speech.nextLine()) }
                        Role.READER, Role.PRIVATE -> {}
                    }
                    waitUntil(quitAt)
                    quit()
                }
            }
        }
    }
}
