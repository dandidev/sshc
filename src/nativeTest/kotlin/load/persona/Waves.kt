package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.config.LoadConfig
import io.github.dandidev.sshc.load.config.Role
import io.github.dandidev.sshc.load.config.RoleMix
import io.github.dandidev.sshc.load.script.Scenario
import io.github.dandidev.sshc.load.script.scenario
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

// A wave shorter than this after its last join is not worth the joining.
private val SHORTEST_WAVE_TAIL = 10.seconds

/**
 * Returns the scenario of waves of the same bots, to see whether the server is back to where it was in each valley
 * between them and after the last wave: each bot joins at a random moment within the join window, talks as its role
 * does, and quits at a random moment of the leave window after the stay; after the time away they join again in the
 * same way. A wave with its valley takes the join window, the stay, the leave window and the time away, and as many of
 * them start as leave the last one at least [SHORTEST_WAVE_TAIL] after its join window; the last wave goes on to the
 * leave window at the end of the run. The bots that
 * only read just read, and nobody crashes. Every random choice comes from [random]. Needs a finite stay and a
 * duration for at least two waves in the [config].
 */
internal fun waves(config: LoadConfig, random: Random): Scenario {
    require(config.stay.isFinite()) { "waves needs --stay, the length of a wave" }
    val period = config.joinWindow + config.stay + config.leaveWindow + config.away
    val lastLeaveStart = config.settleBefore + config.duration - config.leaveWindow
    val lastWave = ((config.duration - config.joinWindow - config.leaveWindow - SHORTEST_WAVE_TAIL) / period).toInt()
    require(lastWave >= 1) {
        "waves needs a duration of at least ${period + config.joinWindow + config.leaveWindow + SHORTEST_WAVE_TAIL} for these windows, stay and time away"
    }
    val gaps = MeanGaps(config)
    val roles = RoleMix(config.users)
    return scenario("waves") {
        for (bot in 0 until config.users) {
            client(botName(bot)) {
                val speech = Speech(random)
                for (wave in 0..lastWave) {
                    val windowStart = config.settleBefore + period * wave
                    val joinAt = windowStart + config.joinWindow * random.nextDouble()
                    val leaveStart = if (wave == lastWave) lastLeaveStart else windowStart + config.joinWindow + config.stay
                    val quitAt = leaveStart + config.leaveWindow * random.nextDouble()
                    waitUntil(joinAt)
                    connect()
                    when (roles.roleOf(bot)) {
                        Role.TALKER -> chatterUntil(joinAt, quitAt, Rhythm(gaps.talker, random)) { say(speech.nextLine()) }
                        Role.OCCASIONAL -> chatterUntil(joinAt, quitAt, Rhythm(gaps.other, random)) { say(speech.nextLine()) }
                        Role.READER -> {}
                    }
                    waitUntil(quitAt)
                    quit()
                }
            }
        }
    }
}
