package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.ServerOptions

private const val CLUSTER_CONFIG_OPTION = "--cluster-config"
private const val NODE_CONFIG_OPTION = "--node-config"

/**
 * What the program of a node takes on its command line: the [server] options, and the files of the [clusterConfigFile]
 * and the [nodeConfigFile].
 */
internal data class NodeOptions(val server: ServerOptions, val clusterConfigFile: String, val nodeConfigFile: String) {
    companion object {
        /**
         * Returns the options that [arguments] give, which end in `--cluster-config <file> --node-config <file>`, or
         * null if they don't, or the arguments before them are no good for [ServerOptions.parseOrNull].
         */
        fun parseOrNull(arguments: List<String>): NodeOptions? {
            val size = arguments.size
            if (size < 4 || arguments[size - 4] != CLUSTER_CONFIG_OPTION || arguments[size - 2] != NODE_CONFIG_OPTION) return null
            val server = ServerOptions.parseOrNull(arguments.dropLast(4)) ?: return null
            return NodeOptions(server, clusterConfigFile = arguments[size - 3], nodeConfigFile = arguments.last())
        }
    }
}
