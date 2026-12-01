package io.github.dandidev.sshc.view

import io.github.dandidev.sshc.chat.Profile

/** What stands before the text a person types: their nick in their color. */
internal data class Prompt(val profile: Profile)
