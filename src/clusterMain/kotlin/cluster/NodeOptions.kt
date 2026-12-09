package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.ServerOptions

private const val CONFIG_OPTION = "--config"

/** What the program of a node takes on its command line: the [server] options, and the [configFile] of the node. */
internal data class NodeOptions(val server: ServerOptions, val configFile: String) {
    companion object {
        /** Returns the options that [arguments] give, which end in `--config <file>`, or null if they don't, or the arguments before them are no good for [ServerOptions.parseOrNull]. */
        fun parseOrNull(arguments: List<String>): NodeOptions? {
            if (arguments.size < 2 || arguments[arguments.size - 2] != CONFIG_OPTION) return null
            val server = ServerOptions.parseOrNull(arguments.dropLast(2)) ?: return null
            return NodeOptions(server, configFile = arguments.last())
        }
    }
}
