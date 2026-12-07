package io.github.dandidev.sshc.load.config

import kotlin.test.Test
import kotlin.test.assertEquals

class RoleMixTest {
    @Test
    fun `twenty users are three talkers and twelve occasional users and five readers`() {
        val roles = RoleMix(20)
        assertEquals(listOf(3, 12, 5), listOf(roles.talkers, roles.occasionals, roles.readers))
        assertEquals(List(3) { Role.TALKER } + List(12) { Role.OCCASIONAL } + List(5) { Role.READER }, (0 until 20).map(roles::roleOf))
    }

    @Test
    fun `two users are one talker and one reader`() {
        val roles = RoleMix(2)
        assertEquals(listOf(1, 0, 1), listOf(roles.talkers, roles.occasionals, roles.readers))
    }
}
