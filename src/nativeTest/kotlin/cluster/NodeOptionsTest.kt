package io.github.dandidev.sshc.cluster

import io.github.dandidev.sshc.ServerOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The command line of a node: the options of the server and its config file. */
class NodeOptionsTest {
    @Test
    fun `the config comes after the server's arguments`() {
        assertEquals(
            NodeOptions(ServerOptions("2200", "key", 10), "node.conf"),
            NodeOptions.parseOrNull(listOf("2200", "key", "10", "--config", "node.conf")),
        )
    }

    @Test
    fun `the config alone leaves the server's defaults`() {
        assertEquals(NodeOptions(ServerOptions(), "node.conf"), NodeOptions.parseOrNull(listOf("--config", "node.conf")))
    }

    @Test
    fun `no config is turned down`() {
        assertNull(NodeOptions.parseOrNull(listOf("2200", "key")))
    }

    @Test
    fun `a config option without a file is turned down`() {
        assertNull(NodeOptions.parseOrNull(listOf("2200", "--config")))
    }

    @Test
    fun `the old option name is turned down`() {
        assertNull(NodeOptions.parseOrNull(listOf("--cluster", "node.conf")))
    }

    @Test
    fun `bad server arguments are turned down`() {
        assertNull(NodeOptions.parseOrNull(listOf("1", "2", "3", "4", "--config", "node.conf")))
    }
}
