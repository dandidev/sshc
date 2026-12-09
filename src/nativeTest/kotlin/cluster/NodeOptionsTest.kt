package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.ServerOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The command line of a node: the options of the server and its two config files. */
class NodeOptionsTest {
    private val files = listOf("--cluster-config", "cluster.conf", "--node-config", "node.conf")

    @Test
    fun `the configs come after the server's arguments`() {
        assertEquals(
            NodeOptions(ServerOptions("2200", "key", 10), "cluster.conf", "node.conf"),
            NodeOptions.parseOrNull(listOf("2200", "key", "10") + files),
        )
    }

    @Test
    fun `the configs alone leave the server's defaults`() {
        assertEquals(NodeOptions(ServerOptions(), "cluster.conf", "node.conf"), NodeOptions.parseOrNull(files))
    }

    @Test
    fun `a missing config is turned down`() {
        assertNull(NodeOptions.parseOrNull(listOf("2200", "key")))
        assertNull(NodeOptions.parseOrNull(files.take(2)))
        assertNull(NodeOptions.parseOrNull(files.drop(2)))
    }

    @Test
    fun `a node config without the cluster config is turned down`() {
        assertNull(NodeOptions.parseOrNull(listOf("2200", "key", "--node-config", "node.conf")))
    }

    @Test
    fun `a config option without a file is turned down`() {
        assertNull(NodeOptions.parseOrNull(listOf("2200", "--cluster-config", "cluster.conf", "--node-config")))
    }

    @Test
    fun `the options in the other order and the old option are turned down`() {
        assertNull(NodeOptions.parseOrNull(files.drop(2) + files.take(2)))
        assertNull(NodeOptions.parseOrNull(listOf("--config", "node.conf")))
    }

    @Test
    fun `bad server arguments are turned down`() {
        assertNull(NodeOptions.parseOrNull(listOf("1", "2", "3", "4") + files))
    }
}
