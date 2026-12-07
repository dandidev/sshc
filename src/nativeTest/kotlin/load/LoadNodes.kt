package io.github.dandidev.sshc.load

private const val MIN_PORT = 1
private const val MAX_PORT = 65535

/** One server of a run: the [port] the bots log in to, and the [pid] of its process, which the run measures. */
internal data class LoadNode(val port: Int, val pid: Int)

/**
 * Returns the nodes that [text] names, as `port:pid` each, separated by commas, in the order given; throws an
 * [IllegalArgumentException] saying what is wrong if there is none, a number is not one, a port is out of range or
 * twice, or a pid is not above 0.
 */
internal fun parseLoadNodes(text: String): List<LoadNode> {
    val nodes = text.split(',').map { part ->
        val (port, pid) = part.split(':').takeIf { it.size == 2 } ?: throw IllegalArgumentException("--nodes must be port:pid,port:pid, not '$part'")
        LoadNode(
            port = port.toIntOrNull()?.takeIf { it in MIN_PORT..MAX_PORT } ?: throw IllegalArgumentException("--nodes has a port that is not 1 to 65535: '$port'"),
            pid = pid.toIntOrNull()?.takeIf { it > 0 } ?: throw IllegalArgumentException("--nodes has a pid that is not a number above 0: '$pid'"),
        )
    }
    require(nodes.map { it.port }.toSet().size == nodes.size) { "--nodes has a port twice" }
    return nodes
}

/**
 * Returns the node the bot numbered [bot] logs in to for its [login]th time, from 0: the bots go round the nodes in
 * turn, and a bot that logs in again goes to the next node, so that one whose node went away finds another.
 */
internal fun List<LoadNode>.nodeOf(bot: Int, login: Int = 0): LoadNode = this[(bot + login) % size]
