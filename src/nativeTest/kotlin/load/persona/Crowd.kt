package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.LoadConfig
import io.github.dandidev.sshc.load.Role
import io.github.dandidev.sshc.load.script.Scenario
import io.github.dandidev.sshc.load.script.scenario
import kotlin.random.Random

/**
 * Returns the scenario of a crowd that comes and goes as in a real chat, over a long run: how many are present follows
 * a curve (see [crowdVisits]), and each bot, in each of its visits, does what its role does: talkers and occasional
 * users say lines, the others read; a visit ends in a quit, or, for the share of the config's abrupt, a crash or a
 * reset. Needs a finite stay, the longest visit, and no private users and no notes. Every random choice comes from [random].
 */
internal fun crowd(config: LoadConfig, random: Random): Scenario {
    require(config.stay.isFinite()) { "crowd needs --stay, the longest visit" }
    require(config.privates == 0 && config.notes == 0.0) { "crowd has no private rooms and no notes" }
    val plan = crowdVisits(config, random)
    val gaps = MeanGaps(config)
    return scenario("crowd") {
        for (bot in 0 until config.users) {
            client(botName(bot)) {
                val speech = Speech(random)
                for (visit in plan[bot]) {
                    waitUntil(visit.start)
                    connect()
                    when (config.roleOf(bot)) {
                        Role.TALKER -> chatterUntil(visit.start, visit.end, Rhythm(gaps.talker, random)) { say(speech.nextLine()) }
                        Role.OCCASIONAL -> chatterUntil(visit.start, visit.end, Rhythm(gaps.other, random)) { say(speech.nextLine()) }
                        Role.READER, Role.PRIVATE -> {}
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
