package app.krewd.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The same cases as the web app's lib/agentOptions.test.ts. */
class AgentOptionsTest {
    private fun list(vararg names: String) = names.map { ConfigChoice(it.lowercase(), it, null) }
    private fun names(m: Models) = m.current.map { it.name } to m.older.map { it.name }
    private fun option(vararg choices: Pair<String, String>, category: String? = null) =
        ConfigOption("x", "X", null, category, null, choices.map { (value, name) -> ConfigChoice(value, name, null) })

    @Test fun aModelIsOlderWhenTheSameOneIsThereInANewerVersion() {
        assertEquals(
            listOf("Default (recommended)", "Opus 5.6", "Haiku 5.5") to listOf("Opus 5.5", "Opus 5", "Haiku 4.5"),
            names(splitModels(list("Default (recommended)", "Opus 5.6", "Haiku 5.5", "Opus 5.5", "Opus 5", "Haiku 4.5"))),
        )
        assertEquals(
            listOf("6.3 Astra", "6.2 Sol", "6 Luna") to listOf("6.2 Astra", "6 Sol", "5.6 Luna"),
            names(splitModels(list("6.3 Astra", "6.2 Astra", "6.2 Sol", "6 Sol", "6 Luna", "5.6 Luna"))),
        )
    }

    @Test fun versionsCompareAsNumbersWhereverTheNewerOneStands() {
        assertEquals(listOf("Opus 4.10") to listOf("Opus 4.9"), names(splitModels(list("Opus 4.9", "Opus 4.10"))))
        assertEquals(listOf("small", "big") to emptyList<String>(), names(splitModels(list("small", "big"))))
        assertEquals(listOf("m 20261231123456789") to listOf("m 5"), names(splitModels(list("m 20261231123456789", "m 5"))))
    }

    @Test fun aVariantIsAModelOfItsOwn() =
        assertEquals(listOf("Opus 5.6", "Opus 5.5 (1M)") to emptyList<String>(), names(splitModels(list("Opus 5.6", "Opus 5.5 (1M)"))))

    @Test fun twoChoicesMakeASwitchWhicheverComesFirst() {
        assertEquals("on", toggleOf(option("on" to "On", "off" to "Off"))?.on?.value)
        assertEquals("Fast", toggleOf(option("off" to "Standard", "fast" to "Fast"))?.on?.name)
        assertEquals("plan", toggleOf(option("default" to "Default", "plan" to "Plan"))?.on?.value)
        assertEquals("a", toggleOf(option("a" to "A", "b" to "B"))?.off?.value)
        assertNull(toggleOf(option("a" to "A", "b" to "B", "c" to "C")))
    }

    @Test fun theOlderModesListBecomesAnOptionOnlyWhenTheAgentHasNone() {
        val modes = listOf(ModeInfo("default", "Manual", ""))
        assertEquals(listOf(LEGACY_MODE to "default"), withModes(emptyList(), modes, "default").map { it.id to it.current })
        val own = listOf(option("a" to "A", category = "mode"))
        assertSame(own, withModes(own, modes, "default"))
        assertEquals(emptyList<ConfigOption>(), withModes(emptyList(), emptyList(), null))
    }
}
