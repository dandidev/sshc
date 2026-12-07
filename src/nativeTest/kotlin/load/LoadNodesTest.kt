package io.github.dandidev.sshc.load

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The `--nodes` option of the generator: which servers it logs in to and measures. */
class LoadNodesTest {
    @Test
    fun `one node or several are read in the order given`() {
        assertEquals(listOf(LoadNode(22222, 100)), parseLoadNodes("22222:100"))
        assertEquals(listOf(LoadNode(22222, 100), LoadNode(22223, 101), LoadNode(22224, 102)), parseLoadNodes("22222:100,22223:101,22224:102"))
    }

    private fun problemOf(text: String) = assertFailsWith<IllegalArgumentException> { parseLoadNodes(text) }.message.orEmpty()

    @Test
    fun `a node that is not port and pid is turned down`() {
        assertTrue("port:pid" in problemOf(""), problemOf(""))
        assertTrue("port:pid" in problemOf("22222"), problemOf("22222"))
        assertTrue("port:pid" in problemOf("22222:1:2"), problemOf("22222:1:2"))
        assertTrue("port:pid" in problemOf("22222:100,"), problemOf("22222:100,"))
    }

    @Test
    fun `a port out of range and a pid that is no number above 0 are turned down`() {
        assertTrue("port" in problemOf("0:100"))
        assertTrue("port" in problemOf("65536:100"))
        assertTrue("port" in problemOf("x:100"))
        assertTrue("pid" in problemOf("22222:0"))
        assertTrue("pid" in problemOf("22222:x"))
    }

    @Test
    fun `a port twice is turned down`() {
        assertTrue("twice" in problemOf("22222:100,22222:101"))
    }

    @Test
    fun `the bots go round the nodes in turn`() {
        val nodes = parseLoadNodes("1:10,2:11,3:12")
        assertEquals(listOf(1, 2, 3, 1, 2, 3, 1), (0..6).map { nodes.nodeOf(it).port })
    }

    @Test
    fun `a bot that logs in again goes to the next node`() {
        val nodes = parseLoadNodes("1:10,2:11,3:12")
        assertEquals(listOf(2, 3, 1, 2), (0..3).map { login -> nodes.nodeOf(1, login).port })
    }
}
