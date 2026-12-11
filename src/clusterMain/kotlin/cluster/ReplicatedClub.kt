package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.Presence
import io.github.dandidev.sshc.club.encodeCommand
import io.github.dandidev.sshc.node.NodeId

/**
 * The club of a node in a cluster, as the house sees it: a command is written as bytes and given to the [log], and what
 * the club says comes from the [replica], which the log changes once a majority has the command. Reactor thread only.
 */
internal class ReplicatedClub(
    private val log: ReplicatedLog,
    private val replica: ClubReplica,
) : Club {
    /**
     * Starts the log, which comes before any other call, and gives it that the machine [node] has begun its run [run]:
     * those who were on its earlier runs have lost their connections, and leave, on every node.
     */
    fun start(node: NodeId, run: Long) {
        log.start(restart = encodeCommand(ClubCommand.NodeRestarted(node, run)))
    }

    override fun apply(command: ClubCommand) = log.propose(encodeCommand(command))

    override fun takeEvents(): Map<Presence, List<ClubEvent>> = replica.takeEvents()

    override fun snapshot(): ByteArray = replica.snapshot()
}

/** Returns the bytes of the command that has the people of [node] leave, as it is taken for gone. */
internal fun nodeLostCommandOf(node: NodeId): ByteArray = encodeCommand(ClubCommand.NodeLost(node))
