package io.github.dandidev.sshc

private const val USAGE = "usage: sshclub-standalone $SERVER_ARGUMENTS_USAGE"

/** Starts the server on its own: the club is in memory and applies every command at once. */
fun main(arguments: Array<String>) {
    val options = ServerOptions.parseOrNull(arguments.toList()) ?: exitWithUsage(USAGE)
    runProgram(options) { _, _ -> Alone() }
}
