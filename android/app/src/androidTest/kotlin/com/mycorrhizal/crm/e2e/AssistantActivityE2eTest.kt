package com.mycorrhizal.crm.e2e

import androidx.compose.ui.test.hasText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #3354 / #3418: one MCP `tools/call` made through the API with a scoped token appears on
 * Settings → Privacy & Security → Assistant activity, newest first, naming the tool and the token
 * it used.
 *
 * The call is made through the real `/mcp` endpoint (the stateless JSON-RPC transport), so the
 * server's own call recorder is what the screen reads — not a seeded history row.
 */
@RunWith(AndroidJUnit4::class)
class AssistantActivityE2eTest : E2eBaseTest() {

    private val tokenName = uniqueName("Assistant token")
    private lateinit var token: E2eBackend.SeedApiToken

    private val tool = "run_cadence_report"

    @Before
    fun makeOneMcpCallWithAToken() {
        token = backend.createApiToken(tokenName, listOf("mcp"))
        backend.callMcpTool(token.token, tool)
        // Confirm the server recorded the call before the UI test reads the history.
        assertTrue(
            "expected the MCP call to be in the owner's history",
            backend.listMcpCalls().any { it.optString("tool") == tool }
        )
    }

    @After
    fun revokeToken() {
        runCatching { backend.revokeApiToken(token.id) }
    }

    @Test
    fun assistantActivityListsTheMcpCallAndItsToken() {
        navigateViaDrawer("Settings")
        waitForText("Settings")
        openSettingsGroup("Privacy & Security")
        clickTextWhenStable("Assistant Activity")
        waitForText("Assistant Activity")

        // The newest row names both the tool and the API token that made the call.
        waitForText(tool)
        // The row renders "<token name> · <date>" as one text node.
        waitFor(hasText(tokenName, substring = true))
    }
}
