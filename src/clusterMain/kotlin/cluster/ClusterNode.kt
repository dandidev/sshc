package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.ClubBase
import io.github.dandidev.sshc.StopRequest
import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.link.NodeLink
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.node.NodeId
import io.github.dandidev.sshc.raft.RaftNode
import io.github.dandidev.sshc.raft.RaftStorage
import io.github.dandidev.sshc.raft.StorageException
import io.github.dandidev.sshc.screen.Screen
import kotlin.time.Duration

/**
 * The [ClubBase] of a program that is one node of several: its club is the [ReplicatedClub], and its beat is the round
 * of the [ReplicatedLog] under it, over the Raft log on this node's disk and the link to the others. Reactor thread only; [startOrNull] starts it on the main thread, before the
 * reactor, which then owns it.
 */
internal class ClusterNode private constructor(
    override val node: NodeId,
    override val club: Club,
    private val log: ReplicatedLog,
) : ClubBase {
    override val wakeFds: List<Int> get() = listOf(log.wakeFd)

    override fun stopRequestOrNull(): StopRequest? {
        if (!log.isCutOff) return null
        Log.error(ClusterLogEvent.CLUSTER, "no leader for too long: this node is cut off and stops")
        return StopRequest.Lost(EXIT_CUT_OFF)
    }

    override fun advance() = log.advance()

    override fun timeUntilDue(): Duration = log.timeUntilDue()

    override fun close() = log.close()

    companion object {
        // Not zero, so that what runs the program starts it again and sees it as a failure.
        private const val EXIT_CUT_OFF = 4

        /**
         * Starts the node [NodeConfig.node] of the cluster [cluster] as [config] says, in its run [run], on the monotonic
         * [clock]; returns null, having told [note] why, if the node is none of the cluster's members, the link can't
         * listen or the Raft log on disk can't be used.
         */
        fun startOrNull(cluster: ClusterConfig, config: NodeConfig, run: Long, clock: () -> Duration, note: (String) -> Unit): ClusterNode? {
            val listenOn = cluster.members[config.node]
                ?: return null.also { note("node config: node ${config.node} is none of the members of the cluster config") }
            val peers = cluster.members - config.node
            val link = NodeLink.startOrNull(
                self = config.node,
                listenOn = listenOn,
                peers = peers,
                clusterKey = config.clusterKey,
                clock = clock,
                note = { note("link: $it") },
            ) ?: return null
            val storage = RaftStorage.open(config.logDirectory) { note("slow write of the Raft log: $it") }
            val replica = ClubReplica(reservedFirst = Screen.NOTICE_MARK, note = note)
            val log = ReplicatedLog(
                raft = RaftNode.create(
                    config.node,
                    cluster.members.keys.sorted(),
                    seed = run.toInt(),
                    heartbeat = cluster.heartbeat,
                    snapshotEvery = config.snapshotEvery,
                    snapshotKeep = config.snapshotKeep,
                ),
                storage = storage,
                link = link,
                replica = replica,
                lostCommandOf = ::nodeLostCommandOf,
                clock = clock,
                note = note,
                silenceWatch = SilenceWatch(peers.keys.sorted(), cluster.silence, clock),
            )
            val club = ReplicatedClub(log, replica)
            try {
                club.start(config.node, run)
            } catch (e: StorageException) {
                note("the Raft log in ${config.logDirectory} can't be used: ${e.message}")
                log.close()
                return null
            }
            note("node ${config.node} of a cluster with ${peers.size} others, listening on $listenOn")
            return ClusterNode(config.node, club, log)
        }
    }
}
