package io.github.dandidev.sshc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The command line that every program of the server takes. */
class ServerOptionsTest {
    @Test
    fun `no arguments give the defaults`() {
        assertEquals(ServerOptions("2222", "hostkey", 256), ServerOptions.parseOrNull(emptyList()))
    }

    @Test
    fun `the arguments give the port the host key and the limit in that order`() {
        assertEquals(ServerOptions("2200", "key", 10), ServerOptions.parseOrNull(listOf("2200", "key", "10")))
    }

    @Test
    fun `a fourth argument is turned down`() {
        assertNull(ServerOptions.parseOrNull(listOf("1", "2", "3", "4")))
    }

    @Test
    fun `a limit that is no number above zero is turned down`() {
        listOf("0", "-1", "many").forEach { assertNull(ServerOptions.parseOrNull(listOf("1", "key", it)), it) }
    }

    @Test
    fun `an option is turned down because this program has none`() {
        assertNull(ServerOptions.parseOrNull(listOf("--config", "node.conf")))
    }
}
