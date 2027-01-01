package com.mycorrhizal.crm

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #4448: the rows that moved are wired to their destinations. [MycorrhizalApp] needs Hilt and
 * cannot be composed here, so its graph is read.
 */
class SettingsNavWiringTest {

    private val app = File("src/main/kotlin/com/mycorrhizal/crm/MycorrhizalApp.kt").readText()

    /** The call that opens [screen] in the graph, up to the end of its argument list. */
    private fun callOf(screen: String): String =
        Regex("""\n( +)$screen\(\n.*?\n\1\)""", RegexOption.DOT_MATCHES_ALL)
            .find(app)?.value.orEmpty()

    private fun passes(screen: String, callback: String): Boolean =
        Regex("""\b$callback =""").containsMatchIn(callOf(screen))

    @Test
    fun `Privacy opens assistant activity, and Account no longer does`() {
        assertEquals(true, passes("PrivacySettingsScreen", "onAssistantActivity"))
        assertEquals(false, passes("AccountSettingsScreen", "onAssistantActivity"))
    }

    @Test
    fun `About opens System status`() {
        assertEquals(true, passes("AboutSettingsScreen", "onSystemStatus"))
    }
}
