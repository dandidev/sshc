package io.github.dandidev.sshc.ssh.internal

import kotlin.test.Test
import kotlin.test.assertEquals

/** The short form of a key's fingerprint, which the chat shows next to a name. */
class KeyFingerprintTest {
    @Test
    fun `the short form is the start of the hash without the algorithm`() =
        assertEquals("atfHV/ye", shortKeyFingerprint("SHA256:atfHV/yeRd+dZg"))

    @Test
    fun `a hash shorter than that is kept whole`() = assertEquals("ab", shortKeyFingerprint("SHA256:ab"))

    @Test
    fun `a fingerprint without the algorithm is cut as it is`() = assertEquals("abcdefgh", shortKeyFingerprint("abcdefghij"))
}
