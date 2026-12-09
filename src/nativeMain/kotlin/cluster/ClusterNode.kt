package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.ClubBase
import io.github.dandidev.sshc.StopRequest
import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.log.Log
import io.github.dandidev.sshc.link.NodeLink
import io.github.dandidev.sshc.raft.NodeId
import io.github.dandidev.sshc.raft.RaftNode
import io.github.dandidev.sshc.raft.RaftStorage
import io.github.dandidev.sshc.raft.StorageException
import io.github.dandidev.sshc.screen.Screen
import kotlin.time.Duration

/**
 * The [ClubBase] of a program that is one node of several: its club is the [ReplicatedClub], over the Raft log on this
 * node's disk and the link to the others. Reactor thread only; [startOrNull] starts it on the main thread, before the
 * reactor, which then owns it.
 */
internal class ClusterNode private constructor(
    override val node: Long,
    private val replicated: ReplicatedClub,
) : ClubBase {
    override val club: Club get() = replicated
    override val wakeFds: List<Int> get() = listOf(replicated.wakeFd)

    override fun stopRequestOrNull(): StopRequest? {
        if (!replicated.isCutOff) return null
        Log.error(ClusterLogEvent.CLUSTER, "no leader for too long: this node is cut off and stops")
        return StopRequest.Lost(EXIT_CUT_OFF)
    }

    override fun advance() = replicated.advance()

    override fun timeUntilDue(): Duration = replicated.timeUntilDue()

    override fun close() = replicated.close()

    companion object {
        // Not zero, so that what runs the program starts it again and sees it as a failure.
        private const val EXIT_CUT_OFF = 4

        /**
         * Starts the node [ClusterConfig.node] as [config] says, in its run [run], on the monotonic [clock]; returns
         * null, having told [note] why, if the link can't listen or the Raft log on disk can't be used.
         */
        fun startOrNull(config: ClusterConfig, run: Long, clock: () -> Duration, note: (String) -> Unit): ClusterNode? {
            val link = NodeLink.startOrNull(
                self = config.node,
                listenOn = config.listenOn,
                peers = config.peers,
                clusterKey = config.clusterKey,
                clock = clock,
                note = { note("link: $it") },
            ) ?: return null
            val storage = RaftStorage.open(config.logDirectory) { note("slow write of the Raft log: $it") }
            val replicated = ReplicatedClub(
                node = config.node,
                run = run,
                raft = RaftNode.create(
                    NodeId(config.node),
                    (config.peers.keys + config.node).sorted().map(::NodeId),
                    seed = run.toInt(),
                    heartbeat = config.heartbeat,
                    snapshotEvery = config.snapshotEvery,
                    snapshotKeep = config.snapshotKeep,
                ),
                storage = storage,
                link = link,
                reservedFirst = Screen.NOTICE_MARK,
                clock = clock,
                note = note,
                silenceWatch = SilenceWatch(config.peers.keys.sorted(), config.silence, clock),
            )
            try {
                replicated.start()
            } catch (e: StorageException) {
                note("the Raft log in ${config.logDirectory} can't be used: ${e.message}")
                replicated.close()
                return null
            }
            return ClusterNode(config.node, replicated)
        }
    }
}
