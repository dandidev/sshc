package io.github.dandidev.sshc.load.persona

import io.github.dandidev.sshc.load.config.LoadConfig
import io.github.dandidev.sshc.load.script.Scenario
import kotlin.random.Random

/** The name of the scenario a run plays when none is asked for. */
internal const val DEFAULT_SCENARIO = "chat"

/** The scenarios a run can be asked to play by name, each made from the run's config and a random source; a new scenario is a new entry. */
internal val SCENARIOS: Map<String, (LoadConfig, Random) -> Scenario> = mapOf(
    DEFAULT_SCENARIO to ::chatScenario,
    "waves" to ::waves,
    "crowd" to ::crowd,
)
