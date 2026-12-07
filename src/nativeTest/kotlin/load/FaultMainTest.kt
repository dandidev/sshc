package io.github.dandidev.sshc.load

import kotlin.test.Test
import kotlin.test.assertEquals

class FaultMainTest {
    @Test
    fun `a node's cluster file names its own link port and the others' with the snapshot settings given`() {
        val given = parseOptions(listOf("--snapshot-every", "20"), FaultOptions.all)
        assertEquals(
            """
            node=2
            listen=127.0.0.1:22323
            peer.1=127.0.0.1:22322
            peer.3=127.0.0.1:22324
            key-file=/run/cluster.key
            log-dir=/run/raft2
            snapshot-every=20

            """.trimIndent(),
            clusterFileOf(2, 3, 22222, "/run", given),
        )
    }
}
