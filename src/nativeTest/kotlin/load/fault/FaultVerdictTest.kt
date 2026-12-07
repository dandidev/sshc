package io.github.dandidev.sshc.load.fault

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class FaultVerdictTest {
    private val nothingMissing: MissingBetween = { _, _, _ -> 0 }

    private fun event(at: Int, kind: FaultEventKind, node: Int) = FaultEvent(at.seconds, kind, node)

    // Node 1 is killed at 100 s; bot 0 and bot 1 were on it, bot 2 on node 2.
    private val kill = FaultVerdict.NodeLost(100.seconds, 1, 100.seconds, "kill")
    private val calm = listOf(
        NodeVisit(0, 1, 10.seconds, until = 101.seconds, isLost = true),
        NodeVisit(0, 2, 103.seconds),
        NodeVisit(1, 1, 12.seconds, until = 100.5.seconds, isLost = true),
        NodeVisit(1, 3, 102.seconds),
        NodeVisit(2, 2, 11.seconds),
    )

    @Test
    fun `a lost node whose bots are told in time and come back and the others lose nothing is as expected`() {
        val finding = kill.judge(calm, nothingMissing)
        assertTrue(finding.isPassed, finding.detail)
        assertEquals("2 bots on it told and back; the others lost nothing", finding.detail)
    }

    @Test
    fun `a bot of the lost node told too late or not back is a problem`() {
        val late = calm.map { if (it.bot == 0 && it.node == 1) it.copy(until = 111.seconds) else it }
        assertEquals("not told within 10s: bot-0", kill.judge(late, nothingMissing).detail)
        val gone = calm.filterNot { it.bot == 1 && it.node == 3 }
        assertEquals("not back: bot-1", kill.judge(gone, nothingMissing).detail)
    }

    @Test
    fun `a bot on another node that loses its connection or a message the others miss is a problem`() {
        val othersLost = calm.map { if (it.bot == 2) it.copy(until = 105.seconds, isLost = true) else it }
        assertFalse(kill.judge(othersLost, nothingMissing).isPassed)
        var asked: Pair<Duration, Duration>? = null
        val finding = kill.judge(calm) { from, until, isCounted ->
            asked = from to until
            if (isCounted(2) && !isCounted(0)) 3 else 0
        }
        assertEquals("3 messages missing", finding.detail, "only the senders that stayed count")
        assertEquals(100.seconds to 110.seconds, asked)
    }

    @Test
    fun `a short freeze in which nobody loses anything is as expected and a lost connection in it is a problem`() {
        val freeze = FaultVerdict.NothingLost(100.seconds, 2, 105.seconds, "freeze 5 s")
        assertTrue(freeze.judge(listOf(NodeVisit(2, 2, 11.seconds)), nothingMissing).isPassed)
        val lost = freeze.judge(listOf(NodeVisit(2, 2, 11.seconds, until = 114.seconds, isLost = true)), nothingMissing)
        assertEquals("lost: bot-2", lost.detail)
    }

    @Test
    fun `kills and stops lose the node and a freeze does only if it lasts the silence`() {
        val verdicts = faultVerdictsOf(
            listOf(
                event(10, FaultEventKind.KILLED, 1), event(20, FaultEventKind.STARTED, 1),
                event(30, FaultEventKind.STOPPED, 2),
                event(40, FaultEventKind.FROZEN, 3), event(45, FaultEventKind.THAWED, 3),
                event(50, FaultEventKind.FROZEN, 3), event(65, FaultEventKind.THAWED, 3),
            ),
            silence = 10.seconds,
        )
        assertEquals(
            listOf(
                FaultVerdict.NodeLost(10.seconds, 1, 10.seconds, "kill"),
                FaultVerdict.NodeLost(30.seconds, 2, 30.seconds, "stop"),
                FaultVerdict.NothingLost(40.seconds, 3, 45.seconds, "freeze 5 s"),
                FaultVerdict.NodeLost(50.seconds, 3, 65.seconds, "freeze 15 s"),
            ),
            verdicts,
        )
    }

    @Test
    fun `a node that ends by itself crashed unless it was cut off by a long freeze just before`() {
        val afterFreeze = listOf(event(50, FaultEventKind.FROZEN, 3), event(65, FaultEventKind.THAWED, 3), event(66, FaultEventKind.EXITED, 3))
        assertTrue(faultVerdictsOf(afterFreeze, silence = 10.seconds).none { it is FaultVerdict.Crashed })
        val crash = faultVerdictsOf(listOf(event(70, FaultEventKind.EXITED, 2)), silence = 10.seconds)
        assertEquals(listOf<FaultVerdict>(FaultVerdict.Crashed(70.seconds, 2)), crash)
        assertFalse(crash.single().judge(emptyList(), nothingMissing).isPassed)
    }
}
