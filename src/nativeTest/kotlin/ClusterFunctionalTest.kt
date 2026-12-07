@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import io.github.dandidev.sshc.cluster.freePort
import io.github.dandidev.sshc.cluster.temporaryDirectory
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.SIGCONT
import platform.posix.SIGKILL
import platform.posix.SIGSTOP
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fwrite
import platform.posix.kill
import platform.posix.system
import kotlin.test.Test
import kotlin.test.assertEquals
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
    // The files of a cluster of three: a key, and a cluster file for each node, which a node reads again when it restarts.
    private class Files {
        val directory = temporaryDirectory()
        private val ports = (1..NODES).associateWith { freePort() }

        init {
            writeFile("$directory/key", ByteArray(KEY_BYTES) { (it + 7).toByte() })
            (1..NODES).forEach { node ->
                val peers = (1..NODES).filter { it != node }.joinToString("\n") { "peer.$it=127.0.0.1:${ports.getValue(it)}" }
                writeFile(
                    clusterFile(node),
                    "node=$node\nlisten=127.0.0.1:${ports.getValue(node)}\n$peers\nkey-file=$directory/key\nlog-dir=$directory/raft$node\n".encodeToByteArray(),
                )
            }
        }

        fun clusterFile(node: Int) = "$directory/node$node.conf"

        fun close() {
            system("rm -rf '$directory'")
        }
    }

    private fun withCluster(test: (Files, MutableMap<Int, TestServer>) -> Unit) {
        val files = Files()
        val servers = mutableMapOf<Int, TestServer>()
        try {
            (1..NODES).forEach { servers[it] = TestServer(clusterFile = files.clusterFile(it)) }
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
        servers[2] = TestServer(clusterFile = files.clusterFile(2))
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
    }
}

private fun writeFile(path: String, bytes: ByteArray) {
    val file = fopen(path, "wb") ?: error("can't write $path")
    bytes.usePinned { fwrite(it.addressOf(0), 1.convert(), bytes.size.convert(), file) }
    fclose(file)
}
