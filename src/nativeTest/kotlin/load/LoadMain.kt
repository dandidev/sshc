@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.load.config.LoadConfig
import io.github.dandidev.sshc.load.config.RoleMix
import io.github.dandidev.sshc.load.fault.BOTS_IN_FILE
import io.github.dandidev.sshc.load.fault.FaultEvent
import io.github.dandidev.sshc.load.fault.FaultEventKind
import io.github.dandidev.sshc.load.fault.FaultFollower
import io.github.dandidev.sshc.load.fault.monotonicNow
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
import kotlin.time.Duration.Companion.seconds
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

private const val EXIT_PROBLEMS_FOUND = 1
private const val EXIT_BAD_USAGE = 2
private const val ROWS_BETWEEN_HEADERS = 20
private const val REPORT_DATA_FILE = "data.js"
private const val FIGURES_FILE = "figures.txt"

/**
 * The load generator as a program: a room of bots chatting with the server for a while, with a live line
 * each second and the data of the report at the end. `scripts/load.sh` starts it beside the server.
 * SIGINT or SIGTERM ends the run early, in the same orderly way. Exits with 1 if the run found problems.
 * `load max-connections [options]` only prints the connection limit the server needs for such a run, so
 * that the script starts the server without knowing how the room is made up; `load --help` prints the options.
 * Once the join window is over it puts [BOTS_IN_FILE] in the report folder, which starts the fault program's plan, and
 * it follows what that program does to the nodes, to measure a node started again and to judge each fault at the end.
 */
fun main(args: Array<String>) {
    if (args.toList() == listOf(HELP_COMMAND)) {
        print(LOAD_USAGE)
        exitProcess(0)
    }
    if (args.firstOrNull() == MAX_CONNECTIONS_COMMAND) {
        val config = usageChecked { loadConfigOf(parseLoadOptions(args.drop(1))) }
        println(ServerFit.connectionLimitOf(config))
        exitProcess(0)
    }
    val options = usageChecked { parseLoadOptions(args.toList()) }
    val config = usageChecked { loadConfigOf(options) }
    val scenario = usageChecked { scenarioOf(options, config) }
    val nodes = usageChecked { parseLoadNodes(LoadOptions.nodes.valueOf(options)) }
    val directory = usageChecked { LoadOptions.reportDir.valueOf(options) }
    val hostKeyFile = usageChecked { LoadOptions.hostKey.valueOf(options) }
    val numberOf = scenario.scripts.withIndex().associate { it.value.name to it.index }
    val hostKey = importKey(hostKeyFile, ::ssh_pki_import_pubkey_file)
    signal(SIGPIPE, SIG_IGN) // a connection the server closed must end that bot only
    ShutdownSignal.install()

    val roles = RoleMix(config.users)
    println("load: ${scenario.name}, ${config.users} bots (${roles.talkers} talkers, ${roles.occasionals} occasional, ${roles.readers} readers), " +
        "${config.duration}, joining in the first ${config.joinWindow}, a message every ${config.minGap}-${config.maxGap}, " +
        "${config.settleBefore} before the first join and ${config.settleAfter} after the last quit")
    val ticksPerSecond = sysconf(_SC_CLK_TCK)
    val rows = mutableListOf<StatusRow>()
    var areBotsIn = false // told to the fault program by a file, once the join window is over
    // The nodes' processes as the fault program starts them again, and what it did, on the run's clock.
    val samplers = nodes.map<LoadNode, ProcessSampler?> { ProcessSampler(it.pid, ticksPerSecond) }.toMutableList()
    val faults = FaultFollower(directory)
    val faultEvents = mutableListOf<FaultEvent>()
    val runStart = monotonicNow()
    val summary = LoadRunner(
        config = config,
        scenario = scenario,
        // Each bot is a person of its own, with a key of its own: one key would be one person logging in again.
        connect = { name, source, login -> TestClient(nodes.nodeOf(numberOf.getValue(name), login).port, name, source, generateKey(), hostKey).also { it.login() } },
        serverSampler = ClusterSampler(nodes.indices.map { node -> { now -> samplers[node]?.sampleOrNull(now) } }),
        generatorSampler = ProcessSampler(getpid(), ticksPerSecond),
        isStopRequested = ShutdownSignal::tryConsumeRequest,
        nodeOf = { number, login -> nodes.indexOf(nodes.nodeOf(number, login)) + 1 },
        faultEvents = { faultEvents },
        onRow = { row ->
            for (event in faults.takeNew()) {
                faultEvents += event.copy(at = event.at - runStart)
                when (event.kind) {
                    FaultEventKind.STARTED -> samplers[event.node - 1] = event.pid?.let { ProcessSampler(it, ticksPerSecond) }
                    FaultEventKind.KILLED, FaultEventKind.STOPPED, FaultEventKind.EXITED -> samplers[event.node - 1] = null
                    FaultEventKind.FROZEN, FaultEventKind.THAWED, FaultEventKind.LEADER -> {}
                }
            }
            if (!areBotsIn && row.second.seconds >= config.settleBefore + config.joinWindow) {
                fclose(fopen("$directory/$BOTS_IN_FILE", "w"))
                areBotsIn = true
            }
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
    val file = LoadOptions.iostatFile.valueOrNull(options) ?: return emptyList()
    val device = LoadOptions.device.valueOrNull(options) ?: exitWithUsage("--device is missing: the device --iostat-file tells of")
    return readTextOrNull(file)?.let { readIostat(it, device) }.orEmpty()
}

// The scenario --scenario names, or the default one; a name that is not in SCENARIOS is a usage error.
private fun scenarioOf(options: Map<String, String>, config: LoadConfig): Scenario {
    val name = LoadOptions.scenario.valueOrNull(options) ?: DEFAULT_SCENARIO
    val make = SCENARIOS[name] ?: throw IllegalArgumentException("--scenario must be one of ${SCENARIOS.keys.joinToString(", ")}")
    return make(config, Random(config.seed))
}

private fun importKey(path: String, import: (String, CValuesRef<ssh_keyVar>) -> Int): ssh_key = memScoped {
    val key = alloc<ssh_keyVar>()
    check(import(path, key.ptr) == SSH_OK) { "can't read the key $path" }
    checkNotNull(key.value) { "the key $path was read as nothing" }
}

// Returns what [read] gives, or ends the program with the usage if it finds an option wrong.
private fun <T> usageChecked(read: () -> T): T = try {
    read()
} catch (e: IllegalArgumentException) {
    exitWithUsage(e.message)
}

private fun exitWithUsage(problem: String?): Nothing {
    fputs("load: $problem\n$LOAD_USAGE", stderr)
    exitProcess(EXIT_BAD_USAGE)
}
