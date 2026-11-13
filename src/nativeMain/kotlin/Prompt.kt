package io.github.dandidev.sshc

import io.github.dandidev.sshc.chat.Profile

/** What stands before the text a person types: their nick in their color, and later their current room. */
internal data class Prompt(val user: Profile)
