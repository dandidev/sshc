package io.github.dandidev.sshc.ssh

import io.github.dandidev.sshc.log.LogOutput

/** Takes what was logged since the last call, each line without its time. The log is the process's own, so a test takes it once before it starts. */
internal fun takeLogged(): List<String> = LogOutput.takeQueued().map { it.substringAfter(' ') }
