package io.github.dandidev.sshc.load

import io.github.dandidev.sshc.load.config.LoadConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class LoadOptionsTest {
    // The `[--name value]` pairs the usage shows, as arguments.
    private val shownDefaults: List<String> =
        Regex("""\[--([a-z-]+) ([^\]]+)]""").findAll(LOAD_USAGE.lineSequence().first()).flatMap { listOf("--${it.groupValues[1]}", it.groupValues[2]) }.toList()

    @Test
    fun `the usage names every option`() {
        for (option in LoadOptions.all) assertTrue("--${option.name} " in LOAD_USAGE, "--${option.name} is not in the usage")
    }

    @Test
    fun `the defaults the usage shows are the config's own and can be given back`() {
        val textOnly = setOf("--iostat-file", "--device", "--scenario")
        val given = shownDefaults.chunked(2).filter { it[0] !in textOnly }.flatten()
        assertTrue(given.size >= 2 * 12, "the usage shows ${given.size / 2} defaults")
        assertEquals(LoadConfig(), loadConfigOf(parseLoadOptions(given)))
    }

    @Test
    fun `an option given is taken and the others keep their defaults`() {
        val config = loadConfigOf(parseLoadOptions(listOf("--users", "40", "--stay", "1m")))
        assertEquals(LoadConfig(users = 40, stay = 1.minutes), config)
    }

    @Test
    fun `the leave window is the join window given unless it is given itself`() {
        assertEquals(30.seconds, loadConfigOf(parseLoadOptions(listOf("--join-window", "30s"))).leaveWindow)
        assertEquals(10.seconds, loadConfigOf(parseLoadOptions(listOf("--join-window", "30s", "--leave-window", "10s"))).leaveWindow)
    }

    @Test
    fun `an unknown option or one without a value is refused`() {
        assertEquals("unknown argument --colour", assertFailsWith<IllegalArgumentException> { parseLoadOptions(listOf("--colour", "red")) }.message)
        assertEquals("every option needs a value", assertFailsWith<IllegalArgumentException> { parseLoadOptions(listOf("--users")) }.message)
    }

    @Test
    fun `a value that is not of its kind is refused with the option's name`() {
        val problem = assertFailsWith<IllegalArgumentException> { loadConfigOf(parseLoadOptions(listOf("--duration", "soon"))) }
        assertEquals("--duration must be a duration such as 30s", problem.message)
    }

    @Test
    fun `a required option that is missing is told by name`() {
        val problem = assertFailsWith<IllegalArgumentException> { LoadOptions.nodes.valueOf(emptyMap()) }
        assertEquals("--nodes is missing", problem.message)
        assertTrue("--nodes <" in LOAD_USAGE, "a required option is shown without brackets")
    }
}
