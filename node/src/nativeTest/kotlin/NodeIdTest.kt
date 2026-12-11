package io.github.dandidev.sshc.node

import kotlin.test.Test
import kotlin.test.assertEquals

/** The name of a node: shown as its number and ordered by it. */
class NodeIdTest {
    @Test
    fun `a node is shown as its number`() {
        assertEquals("node 3", "node ${NodeId(3)}")
        assertEquals("0", NodeId.ALONE.toString())
    }

    @Test
    fun `nodes are ordered by their numbers`() {
        assertEquals(listOf(NodeId(1), NodeId(2), NodeId(10)), listOf(NodeId(10), NodeId(1), NodeId(2)).sorted())
    }
}
