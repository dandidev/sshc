package io.github.dandidev.sshc.visit

import io.github.dandidev.sshc.club.Nick
import io.github.dandidev.sshc.ssh.Client
import io.github.dandidev.sshc.visitlog.VisitLog

/**
 * Someone the [Doorman] let past the door: the [client] they came with, the [nick] their name is, and the [log] of
 * their visit, which began at the door. The [Clubhouse] takes them on to the [Reception].
 */
internal data class Guest(val client: Client, val nick: Nick, val log: VisitLog)
