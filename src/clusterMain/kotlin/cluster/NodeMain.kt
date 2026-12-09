package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.ClubBase
import io.github.dandidev.sshc.exitWithUsage
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.runProgram
import kotlin.time.Duration

private const val USAGE = "usage: sshclub-node [port] [hostkey-file] [max-connections] --config node-config-file"

// Starts this program as the node that the config file says, or returns null, with the reason in the log.
private fun startNodeOrNull(file: String, run: Long, clock: () -> Duration): ClubBase? {
    val note = { message: String -> Log.info(ClusterLogEvent.CLUSTER, message) }
    val text = readFileOrNull(file)?.decodeToString() ?: return null.also { note("node config: $file can't be read") }
    val config = NodeConfig.parseOrNull(text, readFile = ::readFileOrNull, note = note) ?: return null
    val node = ClusterNode.startOrNull(config, run, clock, note) ?: return null
    note("node ${config.node} of a cluster with ${config.peers.size} others, listening on ${config.listenOn}")
    return node
}

/** Starts the server as one node of a cluster, as the node config file named after `--config` says. */
fun main(arguments: Array<String>) {
    val options = NodeOptions.parseOrNull(arguments.toList()) ?: exitWithUsage(USAGE)
    runProgram(options.server) { run, clock -> startNodeOrNull(options.configFile, run, clock) }
}
