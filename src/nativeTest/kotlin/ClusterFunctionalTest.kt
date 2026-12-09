@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import io.github.dandidev.sshc.cluster.temporaryDirectory
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.F_OK
import platform.posix.SIGCONT
import platform.posix.access
import platform.posix.SIGKILL
import platform.posix.SIGSTOP
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fwrite
import platform.posix.kill
import platform.posix.system
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val NODES = 3
private const val USERS = 10
private const val KEY_BYTES = 32
private const val EXIT_CUT_OFF = 4

// Longer than a client waits for a plain answer: an election and a majority come first.
private val CLUSTER_WAIT = 30.seconds

/**
 * Three real `sshc` processes that are one cluster, over loopback: what a person types on one is seen on the others,
 * a node that starts again loses its ghosts, and the people of a node silent for 10 s leave. The Raft log of each is in
 * a directory of its own.
 */
class ClusterFunctionalTest {
    // The files of a cluster of three: a key, the cluster config all of them share, and a node config for each node,
    // with the [extra] lines, which a node reads again when it restarts.
    private class Files(extra: String) {
        val directory = temporaryDirectory()
        private val ports = (1..NODES).associateWith { findFreePort() }

        private val clusterConfigFile = "$directory/cluster.conf"

        init {
            writeFile("$directory/key", ByteArray(KEY_BYTES) { (it + 7).toByte() })
            writeFile(clusterConfigFile, (1..NODES).joinToString("\n") { "node.$it=127.0.0.1:${ports.getValue(it)}" }.encodeToByteArray())
            (1..NODES).forEach { node ->
                writeFile(
                    nodeConfigFile(node),
                    "node=$node\nkey-file=$directory/key\nlog-dir=$directory/raft$node\n$extra".encodeToByteArray(),
                )
            }
        }

        private fun nodeConfigFile(node: Int) = "$directory/node$node.conf"

        fun nodeFiles(node: Int) = NodeFiles(clusterConfigFile, nodeConfigFile(node))

        fun snapshotFile(node: Int) = "$directory/raft$node/snapshot"

        fun close() {
            system("rm -rf '$directory'")
        }
    }

    private fun withCluster(extra: String = "", test: (Files, MutableMap<Int, TestServer>) -> Unit) {
        val files = Files(extra)
        val servers = mutableMapOf<Int, TestServer>()
        try {
            (1..NODES).forEach { servers[it] = TestServer(nodeFiles = files.nodeFiles(it)) }
            test(files, servers)
        } finally {
            servers.values.forEach { it.close() }
            files.close()
        }
    }

    @Test
    fun `ten users on three nodes all hear each other`() = withCluster { _, servers ->
        val users = (0..<USERS).map { index ->
            val server = servers.getValue(index % NODES + 1)
            val client = server.connect("user$index")
            client.await("Welcome", CLUSTER_WAIT)
            client
        }
        users.forEachIndexed { index, client -> client.send("line-$index\r") }
        users.forEachIndexed { index, client ->
            val others = (0..<USERS).filter { it != index }.map { "line-$it" }
            client.awaitAll(others, CLUSTER_WAIT)
        }
    }

    @Test
    fun `a node that starts again has no one of its earlier run in the club`() = withCluster { files, servers ->
        val bob = servers.getValue(1).connect("bob")
        bob.await("Welcome", CLUSTER_WAIT)
        servers.getValue(2).connect("alice").await("Welcome", CLUSTER_WAIT)
        bob.await("alice", CLUSTER_WAIT)
        // A crash: nothing is said, and alice's connection is gone with the process.
        servers.getValue(2).stop(SIGKILL)
        servers[2] = TestServer(nodeFiles = files.nodeFiles(2))
        bob.await("left", CLUSTER_WAIT)
        // Her nick is free again only once the old alice has left: with a ghost, this join would be refused.
        servers.getValue(2).connect("alice").await("Welcome", CLUSTER_WAIT)
    }

    @Test
    fun `the people of a node that is gone leave and can come in on another`() = withCluster { _, servers ->
        val bob = servers.getValue(1).connect("bob")
        bob.await("Welcome", CLUSTER_WAIT)
        servers.getValue(2).connect("alice").await("Welcome", CLUSTER_WAIT)
        bob.await("alice", CLUSTER_WAIT)
        servers.getValue(2).stop(SIGKILL)
        bob.await("left", CLUSTER_WAIT)
        servers.getValue(3).connect("alice").await("Welcome", CLUSTER_WAIT)
    }

    @Test
    fun `a node left alone tells its people that the club is lost and stops with status 4`() = withCluster { _, servers ->
        val alice = servers.getValue(1).connect("alice")
        alice.await("Welcome", CLUSTER_WAIT)
        servers.getValue(2).stop(SIGKILL)
        servers.getValue(3).stop(SIGKILL)
        alice.await("lost contact with the club", CLUSTER_WAIT)
        assertEquals(EXIT_CUT_OFF, servers.getValue(1).awaitExit(CLUSTER_WAIT))
    }

    @Test
    fun `a node that stalls and goes on tells its people that the club is lost`() = withCluster { _, servers ->
        val bob = servers.getValue(1).connect("bob")
        bob.await("Welcome", CLUSTER_WAIT)
        val alice = servers.getValue(2).connect("alice")
        alice.await("Welcome", CLUSTER_WAIT)
        bob.await("alice", CLUSTER_WAIT)
        val stalled = servers.getValue(2).pid
        kill(stalled, SIGSTOP)
        try {
            bob.await("left", CLUSTER_WAIT)
        } finally {
            kill(stalled, SIGCONT)
        }
        alice.await("lost contact with the club", CLUSTER_WAIT)
        // Once it runs again, node 2 either finds itself cut off and stops, or hears the leader and goes on: both are right.
        servers.getValue(2).stop(SIGKILL)
    }

    // Six people on node 1 say 8 lines each, line-0 to line-47, which alice on node 2 hears: no more than the flood guard
    // lets one person say at once, and enough for several snapshots.
    private fun manyTalk(server: TestServer, alice: TestClient) {
        for (talker in 0..<TALKERS) {
            val client = server.connect("talker$talker")
            client.await("Welcome", CLUSTER_WAIT)
            for (line in talker * LINES_EACH..<(talker + 1) * LINES_EACH) {
                client.send("line-$line\r")
                alice.await("line-$line", CLUSTER_WAIT)
            }
        }
    }

    @Test
    fun `a node that starts again after a snapshot shows a newcomer the last lines`() = withCluster(SMALL_SNAPSHOTS) { files, servers ->
        val alice = servers.getValue(2).connect("alice")
        alice.await("Welcome", CLUSTER_WAIT)
        manyTalk(servers.getValue(1), alice)
        servers.getValue(3).stop(SIGKILL)
        assertTrue(access(files.snapshotFile(3), F_OK) == 0, "node 3 wrote no snapshot")
        servers[3] = TestServer(nodeFiles = files.nodeFiles(3))
        servers.getValue(3).connect("carol").awaitAll(listOf("line-28", "line-47"), CLUSTER_WAIT)
    }

    @Test
    fun `a node that was down while the log moved on is sent the snapshot and shows a newcomer the last lines`() =
        withCluster(SMALL_SNAPSHOTS) { files, servers ->
            val alice = servers.getValue(2).connect("alice")
            alice.await("Welcome", CLUSTER_WAIT)
            servers.getValue(3).connect("carol").await("Welcome", CLUSTER_WAIT)
            alice.await("carol", CLUSTER_WAIT)
            servers.getValue(3).stop(SIGKILL)
            // Only a leader that runs lets carol leave: a line passed to node 3 while it was still taken for the leader is lost.
            alice.await("left", CLUSTER_WAIT)
            manyTalk(servers.getValue(1), alice)
            servers[3] = TestServer(nodeFiles = files.nodeFiles(3))
            servers.getValue(3).awaitLog("took the snapshot of the leader", CLUSTER_WAIT)
            servers.getValue(3).connect("dave").awaitAll(listOf("line-28", "line-47"), CLUSTER_WAIT)
        }
}

private const val TALKERS = 6
private const val LINES_EACH = 8

// A snapshot every 20 entries, keeping 10: a few dozen lines are several snapshots, and a node down for them is behind the log.
private const val SMALL_SNAPSHOTS = "snapshot-every=20\nsnapshot-keep=10\n"

private fun writeFile(path: String, bytes: ByteArray) {
    val file = fopen(path, "wb") ?: error("can't write $path")
    bytes.usePinned { fwrite(it.addressOf(0), 1.convert(), bytes.size.convert(), file) }
    fclose(file)
}
