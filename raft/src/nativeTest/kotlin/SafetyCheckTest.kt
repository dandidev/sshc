package io.github.dandidev.sshc.raft

import io.github.dandidev.sshc.node.NodeId
import kotlin.test.Test
import kotlin.test.assertEquals

private fun commands(vararg texts: String): List<List<Byte>> = texts.map { it.encodeToByteArray().toList() }

class SafetyCheckTest {
    private val leaders = setOf(1L to NodeId(1), 2L to NodeId(2))

    @Test
    fun `a run that kept every rule breaks none`() {
        assertEquals(emptyList(), brokenSafetyRules(leaders, listOf(commands("a"), commands("a", "b"), commands("a", "b")), commands("a", "b")))
    }

    @Test
    fun `two leaders in one term break the first rule`() {
        val broken = brokenSafetyRules(leaders + (2L to NodeId(3)), listOf(commands("a")), commands("a"))
        assertEquals(listOf("term 2 had 2 leaders: [2, 3]"), broken)
    }

    @Test
    fun `a node that applied in another order breaks the second rule`() {
        val broken = brokenSafetyRules(leaders, listOf(commands("a", "b"), commands("b")), commands("a", "b"))
        assertEquals(listOf("a node applied 1 commands in another order than 2 applied elsewhere"), broken)
    }

    @Test
    fun `a command applied and missing at the end breaks the third rule`() {
        val broken = brokenSafetyRules(leaders, listOf(commands("a", "b"), commands("a")), commands("a"))
        assertEquals(listOf("the command b was applied and then lost"), broken)
    }
}
