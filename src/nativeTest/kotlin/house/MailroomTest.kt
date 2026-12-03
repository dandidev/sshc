package io.github.dandidev.sshc.house

import io.github.dandidev.sshc.club.Club
import io.github.dandidev.sshc.club.ClubCommand
import io.github.dandidev.sshc.club.ClubEvent
import io.github.dandidev.sshc.club.NickColor
import io.github.dandidev.sshc.club.Profile
import io.github.dandidev.sshc.fingerprint
import io.github.dandidev.sshc.nick
import io.github.dandidev.sshc.presence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the mailroom sends to a real club, and how it keeps what the club says until each is taken. */
class MailroomTest {
    private val mailroom = Mailroom(Club())

    private fun join(name: String) {
        mailroom.send(ClubCommand.Join(presence(name), fingerprint(name), nick(name), NickColor.RED))
    }

    @Test
    fun `what is sent reaches the club and its answer waits for the sender`() {
        join("alice")
        assertEquals(listOf<ClubEvent>(ClubEvent.Welcome(Profile(nick("alice"), NickColor.RED))), mailroom.takeFor(presence("alice")))
    }

    @Test
    fun `a person takes only their own and what is for the others stays`() {
        join("alice")
        join("bob")
        mailroom.takeFor(presence("bob"))
        assertEquals(listOf(presence("alice")), mailroom.takeAll().keys.toList())
    }

    @Test
    fun `everything taken at once leaves nothing behind`() {
        join("alice")
        join("bob")
        mailroom.takeAll()
        assertTrue(mailroom.takeAll().isEmpty())
        assertTrue(mailroom.takeFor(presence("alice")).isEmpty())
    }
}
