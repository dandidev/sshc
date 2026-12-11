package io.github.dandidev.sshc

private const val DEFAULT_PORT = "2222"
private const val DEFAULT_HOSTKEY = "hostkey"
private const val MAX_ARGUMENTS = 3
private const val OPTION_MARK = "--"
private const val MIN_CONNECTION_LIMIT = 1

// Logins in progress count too: an unauthenticated client holds a socket and a slot just the same.
internal const val DEFAULT_MAX_CONNECTIONS = 256

/** The arguments of [ServerOptions] as a usage line writes them. */
internal const val SERVER_ARGUMENTS_USAGE = "[port] [hostkey-file] [max-connections]"

/** What every program of the server takes on its command line: the [port], the [hostkeyFile] and the [maxConnections]. */
internal data class ServerOptions(
    val port: String = DEFAULT_PORT,
    val hostkeyFile: String = DEFAULT_HOSTKEY,
    val maxConnections: Int = DEFAULT_MAX_CONNECTIONS,
) {
    companion object {
        /** Returns the options that [arguments] give, or null if there are too many, the limit is not a number from 1, or one is taken for an option (`--...`), which this program has none of. */
        fun parseOrNull(arguments: List<String>): ServerOptions? {
            if (arguments.size > MAX_ARGUMENTS || arguments.any { it.startsWith(OPTION_MARK) }) return null
            val limit = arguments.getOrNull(2)?.let { it.toIntOrNull()?.takeIf { n -> n >= MIN_CONNECTION_LIMIT } ?: return null }
            return ServerOptions(
                port = arguments.getOrElse(0) { DEFAULT_PORT },
                hostkeyFile = arguments.getOrElse(1) { DEFAULT_HOSTKEY },
                maxConnections = limit ?: DEFAULT_MAX_CONNECTIONS,
            )
        }
    }
}
