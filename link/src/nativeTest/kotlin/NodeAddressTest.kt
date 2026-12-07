package io.github.dandidev.sshc.link

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The address of a node: an IPv4 number and a port, never a name. */
class NodeAddressTest {
    @Test
    fun `an IPv4 number and a port is an address that prints as it was written`() {
        val address = assertNotNull(NodeAddress.ofOrNull("10.0.0.3:7003"))
        assertEquals(listOf(10, 0, 0, 3), address.parts)
        assertEquals(7003, address.port)
        assertEquals("10.0.0.3:7003", address.toString())
        assertEquals(address, NodeAddress.ofOrNull("10.0.0.3:7003"))
    }

    @Test
    fun `the ends of the ranges are addresses`() {
        assertNotNull(NodeAddress.ofOrNull("0.0.0.0:1"))
        assertNotNull(NodeAddress.ofOrNull("255.255.255.255:65535"))
    }

    @Test
    fun `a name or anything else that is not an IPv4 number and a port is not an address`() {
        val wrong = listOf(
            "localhost:7001", "127.0.0.1", "127.0.0.1:", ":7001", "127.0.0:7001", "127.0.0.1.1:7001", "127..0.1:7001",
            "127.0.0.256:7001", "127.0.0.-1:7001", "127.0.0.+1:7001", "127.0.0.1:0", "127.0.0.1:65536", "127.0.0.1:x", "",
        )
        for (text in wrong) assertNull(NodeAddress.ofOrNull(text), text)
    }
}
