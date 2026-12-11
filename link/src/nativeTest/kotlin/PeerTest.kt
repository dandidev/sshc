package io.github.dandidev.sshc.link

import io.github.dandidev.sshc.link.internal.Peer
import io.github.dandidev.sshc.node.NodeId
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The queue of a node that the link knows, and when it tells that it drops. */
class PeerTest {
    private val peer = Peer(NodeId(2), checkNotNull(NodeAddress.ofOrNull("127.0.0.1:7002")), dials = true)

    @Test
    fun `a queue within its limit drops nothing`() {
        assertFalse(peer.enqueue(ByteArray(4), maxBytes = 8))
        assertFalse(peer.enqueue(ByteArray(4), maxBytes = 8))
    }

    @Test
    fun `a queue over its limit tells that it drops only the first time`() {
        peer.enqueue(ByteArray(4), maxBytes = 8)
        peer.enqueue(ByteArray(4), maxBytes = 8)
        assertTrue(peer.enqueue(ByteArray(4), maxBytes = 8))
        assertFalse(peer.enqueue(ByteArray(4), maxBytes = 8))
    }
}
