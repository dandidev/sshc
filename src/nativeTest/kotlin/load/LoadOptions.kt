package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.load.config.LoadConfig
import io.github.dandidev.sshc.load.persona.DEFAULT_SCENARIO
import kotlin.time.Duration

/**
 * One option of the load generator, `--[name] <value>`: the usage shows it with [shown], its default or what it stands
 * for, and a value that [parse] makes nothing of is not [kind].
 */
internal class LoadOption<T : Any>(
    val name: String,
    private val shown: String,
    private val kind: String,
    private val isRequired: Boolean = false,
    private val parse: (String) -> T?,
) {
    /** The option as the usage shows it. */
    val usage: String get() = if (isRequired) "--$name <$shown>" else "[--$name $shown]"

    /** Returns its value in [given], or null if it isn't there; throws [IllegalArgumentException] if it isn't [kind]. */
    fun valueOrNull(given: Map<String, String>): T? =
        given[name]?.let { parse(it) ?: throw IllegalArgumentException("--$name must be $kind") }

    /** Returns its value in [given]; throws [IllegalArgumentException] if it is missing or isn't [kind]. */
    fun valueOf(given: Map<String, String>): T = valueOrNull(given) ?: throw IllegalArgumentException("--$name is missing")
}

private val DEFAULTS = LoadConfig()
private const val A_NUMBER = "a number"
private const val A_DURATION = "a duration such as 30s"

private fun durationOption(name: String, default: Duration) = LoadOption(name, "$default", A_DURATION, parse = Duration::parseOrNull)

private fun textOption(name: String, shown: String, isRequired: Boolean = false) =
    LoadOption(name, shown, "a text", isRequired) { it }

/** The options of the load generator, `--name value` each. */
internal object LoadOptions {
    val nodes = textOption("nodes", "port:pid,port:pid,...", isRequired = true)
    val hostKey = textOption("host-key", "public key file", isRequired = true)
    val reportDir = textOption("report-dir", "dir", isRequired = true)
    val iostatFile = textOption("iostat-file", "file")
    val device = textOption("device", "name")
    val scenario = textOption("scenario", DEFAULT_SCENARIO)
    val maxPresent = LoadOption("max-present", "${DEFAULTS.maxPresent}", A_NUMBER, parse = String::toIntOrNull)
    val users = LoadOption("users", "${DEFAULTS.users}", A_NUMBER, parse = String::toIntOrNull)
    val duration = durationOption("duration", DEFAULTS.duration)
    val joinWindow = durationOption("join-window", DEFAULTS.joinWindow)
    val leaveWindow = durationOption("leave-window", DEFAULTS.leaveWindow)
    val minGap = durationOption("min-gap", DEFAULTS.minGap)
    val maxGap = durationOption("max-gap", DEFAULTS.maxGap)
    val seed = LoadOption("seed", "${DEFAULTS.seed}", A_NUMBER, parse = String::toIntOrNull)
    val settleBefore = durationOption("settle-before", DEFAULTS.settleBefore)
    val settleAfter = durationOption("settle-after", DEFAULTS.settleAfter)
    val stay = durationOption("stay", DEFAULTS.stay)
    val away = durationOption("away", DEFAULTS.away)
    val abrupt = LoadOption("abrupt", "${DEFAULTS.abrupt}", "a number such as 0.2", parse = String::toDoubleOrNull)

    /** Every option, in the order the usage shows them; a new option is a new entry. */
    val all: List<LoadOption<*>> = listOf(
        nodes, hostKey, reportDir, iostatFile, device, scenario, maxPresent, users, duration, joinWindow, leaveWindow, minGap, maxGap,
        seed, settleBefore, settleAfter, stay, away, abrupt,
    )
}

/** The command that only prints the connection limit a run needs. */
internal const val MAX_CONNECTIONS_COMMAND = "max-connections"

/** The command that only prints [LOAD_USAGE]. */
internal const val HELP_COMMAND = "--help"

/** How the load generator is called, from [LoadOptions.all]. */
internal val LOAD_USAGE: String =
    "usage: load ${LoadOptions.all.joinToString(" ") { it.usage }}\n" +
        "       load $MAX_CONNECTIONS_COMMAND [the same options]\n" +
        "       load $HELP_COMMAND\n"

/**
 * Returns the options of [args], `--name value` pairs, by name; throws [IllegalArgumentException] if one has no value or
 * isn't one of [LoadOptions.all].
 */
internal fun parseLoadOptions(args: List<String>): Map<String, String> = parseOptions(args, LoadOptions.all)

/**
 * Returns the options of [args], `--name value` pairs, by name; throws [IllegalArgumentException] if one has no value or
 * isn't one of [options].
 */
internal fun parseOptions(args: List<String>, options: List<LoadOption<*>>): Map<String, String> {
    require(args.size % 2 == 0) { "every option needs a value" }
    val known = options.map { it.name }.toSet()
    return args.chunked(2).associate { (name, value) ->
        val option = name.removePrefix("--")
        require(name.startsWith("--") && option in known) { "unknown argument $name" }
        option to value
    }
}

/**
 * Returns the config that the options [given] say, with the defaults for those not given; throws
 * [IllegalArgumentException] if one is wrong or the server would refuse its rate of messages. The leave window is the
 * join window unless it is given.
 */
internal fun loadConfigOf(given: Map<String, String>): LoadConfig {
    val joinWindow = LoadOptions.joinWindow.valueOrNull(given) ?: DEFAULTS.joinWindow
    return LoadConfig(
        users = LoadOptions.users.valueOrNull(given) ?: DEFAULTS.users,
        duration = LoadOptions.duration.valueOrNull(given) ?: DEFAULTS.duration,
        joinWindow = joinWindow,
        leaveWindow = LoadOptions.leaveWindow.valueOrNull(given) ?: joinWindow,
        minGap = LoadOptions.minGap.valueOrNull(given) ?: DEFAULTS.minGap,
        maxGap = LoadOptions.maxGap.valueOrNull(given) ?: DEFAULTS.maxGap,
        seed = LoadOptions.seed.valueOrNull(given) ?: DEFAULTS.seed,
        settleBefore = LoadOptions.settleBefore.valueOrNull(given) ?: DEFAULTS.settleBefore,
        settleAfter = LoadOptions.settleAfter.valueOrNull(given) ?: DEFAULTS.settleAfter,
        stay = LoadOptions.stay.valueOrNull(given) ?: DEFAULTS.stay,
        away = LoadOptions.away.valueOrNull(given) ?: DEFAULTS.away,
        maxPresent = LoadOptions.maxPresent.valueOrNull(given) ?: DEFAULTS.maxPresent,
        abrupt = LoadOptions.abrupt.valueOrNull(given) ?: DEFAULTS.abrupt,
    ).also(ServerFit::checkMessageRate)
}
