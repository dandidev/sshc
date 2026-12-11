package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.ClubBase
import io.github.dandidev.sshc.SERVER_ARGUMENTS_USAGE
import io.github.dandidev.sshc.exitWithUsage
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.runProgram
import kotlin.time.Duration

private const val USAGE = "usage: sshclub-node $SERVER_ARGUMENTS_USAGE --cluster-config cluster-config-file --node-config node-config-file"

// Starts this program as the node that the two config files say, or returns null, with the reason in the log.
private fun startNodeOrNull(options: NodeOptions, run: Long, clock: () -> Duration): ClubBase? {
    val note = { message: String -> Log.info(ClusterLogEvent.CLUSTER, message) }
    val clusterText = readFileOrNull(options.clusterConfigFile)?.decodeToString()
        ?: return null.also { note("cluster config: ${options.clusterConfigFile} can't be read") }
    val cluster = ClusterConfig.parseOrNull(clusterText, note) ?: return null
    val nodeText = readFileOrNull(options.nodeConfigFile)?.decodeToString()
        ?: return null.also { note("node config: ${options.nodeConfigFile} can't be read") }
    val config = NodeConfig.parseOrNull(nodeText, readFile = ::readFileOrNull, note = note) ?: return null
    return ClusterNode.startOrNull(cluster, config, run, clock, note)
}

/** Starts the server as one node of a cluster, as the cluster config and the node config files named after `--cluster-config` and `--node-config` say. */
fun main(arguments: Array<String>) {
    val options = NodeOptions.parseOrNull(arguments.toList()) ?: exitWithUsage(USAGE)
    runProgram(options.server) { run, clock -> startNodeOrNull(options, run, clock) }
}
