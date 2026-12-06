@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.TestClient
import io.github.dandidev.sshc.generateKey
import io.github.dandidev.sshc.load.persona.DEFAULT_SCENARIO
import io.github.dandidev.sshc.load.persona.SCENARIOS
import io.github.dandidev.sshc.load.script.Scenario
import io.github.dandidev.sshc.native.ShutdownSignal
import kotlinx.cinterop.CValuesRef
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import libssh.SSH_OK
import libssh.ssh_key
import libssh.ssh_keyVar
import libssh.ssh_pki_import_pubkey_file
import platform.posix.SIGPIPE
import platform.posix.SIG_IGN
import platform.posix._SC_CLK_TCK
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fopen
import platform.posix.fputs
import platform.posix.getpid
import platform.posix.signal
import platform.posix.stderr
import platform.posix.stdout
import platform.posix.sysconf
import kotlin.random.Random
import kotlin.system.exitProcess
import kotlin.time.Duration

private const val EXIT_PROBLEMS_FOUND = 1
private const val EXIT_BAD_USAGE = 2
private const val ROWS_BETWEEN_HEADERS = 20
private const val REPORT_DATA_FILE = "data.js"
private const val FIGURES_FILE = "figures.txt"
private const val MAX_CONNECTIONS_COMMAND = "max-connections"
private val KNOWN_OPTIONS = setOf(
    "users", "duration", "join-window", "min-gap", "max-gap", "seed", "settle-before", "settle-after", "stay", "away", "abrupt",
    "scenario", "max-present", "nodes", "host-key", "report-dir", "iostat-file", "device",
)
private const val USAGE =
    "usage: load --nodes <port:pid,port:pid,...> --host-key <public key file> --report-dir <dir> " +
        "[--iostat-file <file> --device <name>] [--scenario chat] [--max-present 150] [--users 20] [--duration 20m] [--join-window 2m] [--min-gap 1s] [--max-gap 5s] [--seed 1] [--settle-before 2m] [--settle-after 2m] [--stay infinite] [--away 30s] [--abrupt 0]\n" +
        "       load max-connections [the same options]\n"

/**
 * The load generator as a program: a room of bots chatting with the server for a while, with a live line
 * each second and the data of the report at the end. `scripts/load.sh` starts it beside the server.
 * SIGINT or SIGTERM ends the run early, in the same orderly way. Exits with 1 if the run found problems.
 * `load max-connections [options]` only prints the connection limit the server needs for such a run, so
 * that the script starts the server without knowing how the room is made up.
 */
fun main(args: Array<String>) {
    if (args.firstOrNull() == MAX_CONNECTIONS_COMMAND) {
        val config = try {
            parseOptions(args.drop(1).toTypedArray()).toConfig()
        } catch (e: IllegalArgumentException) {
            exitWithUsage(e.message)
        }
        println(config.maxConnections)
        exitProcess(0)
    }
    val options = try {
        parseOptions(args)
    } catch (e: IllegalArgumentException) {
        exitWithUsage(e.message)
    }
    val config = try {
        options.toConfig()
    } catch (e: IllegalArgumentException) {
        exitWithUsage(e.message)
    }
    val scenario = try {
        scenarioOf(options, config)
    } catch (e: IllegalArgumentException) {
        exitWithUsage(e.message)
    }
    val nodes = try {
        parseLoadNodes(options.required("nodes"))
    } catch (e: IllegalArgumentException) {
        exitWithUsage(e.message)
    }
    val numberOf = scenario.scripts.withIndex().associate { it.value.name to it.index }
    val directory = options.required("report-dir")
    val hostKey = importKey(options.required("host-key"), ::ssh_pki_import_pubkey_file)
    signal(SIGPIPE, SIG_IGN) // a connection the server closed must end that bot only
    ShutdownSignal.install()

    println("load: ${scenario.name}, ${config.users} bots (${config.talkers} talkers, ${config.occasionals} occasional, ${config.readers} readers), " +
        "${config.duration}, joining in the first ${config.joinWindow}, a message every ${config.minGap}-${config.maxGap}, " +
        "${config.settleBefore} before the first join and ${config.settleAfter} after the last quit")
    val ticksPerSecond = sysconf(_SC_CLK_TCK)
    val rows = mutableListOf<StatusRow>()
    val summary = LoadRunner(
        config = config,
        scenario = scenario,
        // Each bot is a person of its own, with a key of its own: one key would be one person logging in again.
        connect = { name, source -> TestClient(nodes.nodeOf(numberOf.getValue(name)).port, name, source, generateKey(), hostKey).also { it.login() } },
        serverSampler = ClusterSampler.of(nodes.map { ProcessSampler(it.pid, ticksPerSecond) }),
        generatorSampler = ProcessSampler(getpid(), ticksPerSecond),
        isStopRequested = ShutdownSignal::tryConsumeRequest,
        onRow = { row ->
            if (rows.size % ROWS_BETWEEN_HEADERS == 0) println(STATUS_HEADER)
            rows += row
            println(row.toStatusLine())
            fflush(stdout)
        },
    ).run()

    val shownRows = rows.withDisk(diskOf(options))
    print(summary.toSummaryText())
    val data = fopen("$directory/$REPORT_DATA_FILE", "w") ?: error("can't write the report data in $directory")
    fputs(toReportScript(summary, shownRows), data)
    fclose(data)
    val figures = fopen("$directory/$FIGURES_FILE", "w") ?: error("can't write the figures in $directory")
    fputs(toFiguresText(summary, shownRows), figures)
    fclose(figures)
    // The process's end frees the bots' connections, which have all quit by now.
    exitProcess(if (summary.isClean) 0 else EXIT_PROBLEMS_FOUND)
}

// What iostat said of the device while the run went on, if --iostat-file and --device say where to look; a file that
// can't be read, or has nothing of the device, is no disk, and the run goes on without it.
private fun diskOf(options: Map<String, String>): List<DiskRow> {
    val file = options["iostat-file"] ?: return emptyList()
    val device = options["device"] ?: exitWithUsage("--device is missing: the device --iostat-file tells of")
    return readTextOrNull(file)?.let { readIostat(it, device) }.orEmpty()
}

// The scenario --scenario names, or the default one; a name that is not in SCENARIOS is a usage error.
private fun scenarioOf(options: Map<String, String>, config: LoadConfig): Scenario {
    val name = options["scenario"] ?: DEFAULT_SCENARIO
    val make = SCENARIOS[name] ?: throw IllegalArgumentException("--scenario must be one of ${SCENARIOS.keys.joinToString(", ")}")
    return make(config, Random(config.seed))
}

private fun Map<String, String>.required(name: String) = this[name] ?: exitWithUsage("--$name is missing")

private fun Map<String, String>.toConfig(): LoadConfig {
    val defaults = LoadConfig()
    return LoadConfig(
        users = this["users"]?.let { it.toIntOrNull() ?: throw IllegalArgumentException("--users must be a number") } ?: defaults.users,
        duration = durationOf("duration") ?: defaults.duration,
        joinWindow = durationOf("join-window") ?: defaults.joinWindow,
        minGap = durationOf("min-gap") ?: defaults.minGap,
        maxGap = durationOf("max-gap") ?: defaults.maxGap,
        seed = this["seed"]?.let { it.toIntOrNull() ?: throw IllegalArgumentException("--seed must be a number") } ?: defaults.seed,
        settleBefore = durationOf("settle-before") ?: defaults.settleBefore,
        settleAfter = durationOf("settle-after") ?: defaults.settleAfter,
        stay = durationOf("stay") ?: defaults.stay,
        away = durationOf("away") ?: defaults.away,
        maxPresent = this["max-present"]?.let { it.toIntOrNull() ?: throw IllegalArgumentException("--max-present must be a number") } ?: defaults.maxPresent,
        abrupt = this["abrupt"]?.let { it.toDoubleOrNull() ?: throw IllegalArgumentException("--abrupt must be a number such as 0.2") } ?: defaults.abrupt,
    )
}

private fun Map<String, String>.durationOf(name: String): Duration? =
    this[name]?.let { Duration.parseOrNull(it) ?: throw IllegalArgumentException("--$name must be a duration such as 30s") }

private fun parseOptions(args: Array<String>): Map<String, String> {
    require(args.size % 2 == 0) { "every option needs a value" }
    return args.toList().chunked(2).associate { (name, value) ->
        val option = name.removePrefix("--")
        require(name.startsWith("--") && option in KNOWN_OPTIONS) { "unknown argument $name" }
        option to value
    }
}

private fun importKey(path: String, import: (String, CValuesRef<ssh_keyVar>) -> Int): ssh_key = memScoped {
    val key = alloc<ssh_keyVar>()
    check(import(path, key.ptr) == SSH_OK) { "can't read the key $path" }
    key.value!!
}

private fun exitWithUsage(problem: String?): Nothing {
    fputs("load: $problem\n$USAGE", stderr)
    exitProcess(EXIT_BAD_USAGE)
}
