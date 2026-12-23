package com.mycorrhizal.crm.e2e

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.intent.IntentCallback
import androidx.test.runner.intent.IntentMonitorRegistry
import androidx.test.runner.intent.IntentStubber
import androidx.test.runner.intent.IntentStubberRegistry
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #3358 / #3418: export a contact as Markdown from the contact detail and prove the outgoing
 * share intent is a `text/markdown` document whose bytes carry the contact's name.
 *
 * The outgoing intent is observed with androidx.test.runner's intent monitor (the helper the
 * share/deep-link suites use) and stubbed so the system chooser is not left on screen; the
 * FileProvider stream is read back from the test process.
 */
@RunWith(AndroidJUnit4::class)
class MarkdownExportE2eTest : E2eBaseTest() {

    private val given = uniqueName("Markdown")
    private val surname = "Export"
    private val displayName = "$given $surname"

    private val captured = CopyOnWriteArrayList<Intent>()
    private val callback = IntentCallback { intent -> captured += intent }
    private var stubbed = false

    @Before
    fun seedContact() {
        createTestContact(given, surname)
        if (!IntentStubberRegistry.isLoaded()) {
            IntentStubberRegistry.load(
                IntentStubber { intent ->
                    // Do not launch the system resolver: capture is enough, and leaving it on
                    // screen would obscure the next test.
                    if (intent.action == Intent.ACTION_CHOOSER) {
                        Instrumentation.ActivityResult(Activity.RESULT_OK, null)
                    } else {
                        null
                    }
                }
            )
            stubbed = true
        }
        IntentMonitorRegistry.getInstance().addIntentCallback(callback)
    }

    @After
    fun restore() {
        IntentMonitorRegistry.getInstance().removeIntentCallback(callback)
        if (stubbed) IntentStubberRegistry.reset()
        // Fallback when another stubber owned the registry: dismiss the real chooser.
        if (!stubbed) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        }
    }

    @Test
    fun shareMarkdownCarriesATextMarkdownDocumentWithTheContactName() {
        navigateViaDrawer("Contacts")
        searchFor(given)
        waitForText(displayName)
        compose.onNodeWithText(displayName).performClick()
        waitForContentDescription("Edit contact")

        clickContentDescription("Contact actions")
        clickTextWhenStable("Export")
        waitForText("Share as Markdown")

        // The nested Export submenu is still animating in when the item first exists, and a tap
        // that lands mid-animation is swallowed without closing the menu. Re-tap until the
        // hand-off fires.
        val deadline = System.currentTimeMillis() + 30_000L
        while (captured.none { it.action == Intent.ACTION_CHOOSER } &&
            System.currentTimeMillis() < deadline
        ) {
            runCatching { compose.onNodeWithText("Share as Markdown").performClick() }
            Thread.sleep(1_000)
        }
        val chooser = waitForChooser()
        val share = IntentCompat.getParcelableExtra(
            chooser,
            Intent.EXTRA_INTENT,
            Intent::class.java
        )
        assertNotNull("the chooser must wrap an ACTION_SEND intent", share)
        assertEquals("text/markdown", share!!.type)

        val stream = IntentCompat.getParcelableExtra(share, Intent.EXTRA_STREAM, Uri::class.java)
        assertNotNull("the Markdown export must attach its FileProvider stream", stream)
        val text = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
            .openInputStream(stream!!)!!.use { input ->
            String(input.readBytes(), Charsets.UTF_8)
        }
        assertTrue(
            "the shared Markdown document must carry the contact's name, was: $text",
            text.contains(displayName)
        )
    }

    /** Polls for the recorded ACTION_CHOOSER the export hand-off starts. */
    private fun waitForChooser(): Intent {
        val deadline = System.currentTimeMillis() + 30_000L
        while (System.currentTimeMillis() < deadline) {
            captured.firstOrNull { it.action == Intent.ACTION_CHOOSER }?.let { return it }
            Thread.sleep(100)
        }
        error("no ACTION_CHOOSER was sent by the Markdown export")
    }
}
