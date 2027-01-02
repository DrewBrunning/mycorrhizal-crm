package com.mycorrhizal.crm.feature.settings

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import com.mycorrhizal.crm.domain.backup.BundleBackupStatus
import com.mycorrhizal.crm.domain.repository.BundleBackupRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.ExportRepository
import com.mycorrhizal.crm.domain.repository.RecoveryRepository
import com.mycorrhizal.crm.domain.repository.RelationshipEdgeRepository
import com.mycorrhizal.crm.domain.repository.UnsentSummary
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// The DataScreen composable had no UI test — DataViewModelTest covers the
// view-model only. This pins the "Suggest addresses" primary action (a filled
// Button, matching the sibling "Suggest relationships") and its wiring to the
// address scan, plus the full-dataset export rows (issue #710). The screen's
// body is a verticalScroll Column (like SettingsScreen), so every row is
// always composed and performScrollTo() reliably brings it into view.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DataScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val contactRepository = mockk<ContactRepository>()
    private val relationshipEdgeRepository = mockk<RelationshipEdgeRepository>()
    private val exportRepository = mockk<ExportRepository>()
    private val backupStatus = kotlinx.coroutines.flow.MutableStateFlow(BundleBackupStatus())
    private val bundleBackupRepository = mockk<BundleBackupRepository> {
        every { observeStatus() } returns backupStatus
    }

    private val summary = kotlinx.coroutines.flow.MutableStateFlow<UnsentSummary?>(null)
    private val recoveryRepository = mockk<RecoveryRepository> {
        every { observeSummary() } returns summary
    }

    /** Records what the screen asked the system file picker for; nothing is ever picked. */
    private class RecordingPickers : ActivityResultRegistryOwner {
        val launched = mutableListOf<Any?>()

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                launched += input
            }
        }
    }

    private val pickers = RecordingPickers()

    private fun setScreen(
        onCustomExport: () -> Unit = {},
        onRestoreBundle: () -> Unit = {},
        onUnsentItems: () -> Unit = {}
    ) {
        val viewModel = DataViewModel(
            contactRepository,
            relationshipEdgeRepository,
            exportRepository,
            bundleBackupRepository,
            recoveryRepository
        )
        composeTestRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides pickers) {
                MycorrhizalTheme {
                    DataScreen(
                        onMenuClick = {},
                        onCustomExport = onCustomExport,
                        onRestoreBundle = onRestoreBundle,
                        onUnsentItems = onUnsentItems,
                        viewModel = viewModel
                    )
                }
            }
        }
    }

    @Test
    fun `suggest addresses is a displayed, clickable action`() {
        setScreen()

        composeTestRule.onNodeWithText("Suggest addresses")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHasClickAction()
    }

    @Test
    fun `tapping suggest addresses runs the address scan`() {
        coEvery { contactRepository.suggestContactAddresses() } returns Result.success(emptyList())
        setScreen()

        composeTestRule.onNodeWithText("Suggest addresses").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        coVerify { contactRepository.suggestContactAddresses() }
    }

    @Test
    fun `the export section offers every dataset format`() {
        setScreen()

        composeTestRule.onNodeWithText("Export CSV backup").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Export vCard 4.0").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Export vCard 3.0").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Export JSContact").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Export audit log").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `tapping export csv fetches the full csv backup`() {
        coEvery { exportRepository.exportDataCsv() } returns Result.success("csv".toByteArray())
        setScreen()

        composeTestRule.onNodeWithText("Export CSV backup").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        coVerify { exportRepository.exportDataCsv() }
    }

    @Test
    fun `tapping custom export navigates to the field picker`() {
        var navigated = false
        setScreen(onCustomExport = { navigated = true })

        composeTestRule.onNodeWithText("Custom export…").performScrollTo().performClick()

        assertTrue(navigated)
    }

    // --- Issue #1264: account bundle export + restore entry points ---------------

    @Test
    fun `the account bundle export row is offered`() {
        setScreen()

        composeTestRule.onNodeWithText(
            "Account bundle (backup without attachments)"
        ).performScrollTo().assertIsDisplayed()
    }

    // --- Issue #4429: say what the full-fidelity exports hold before writing one -----

    private fun tapBundleRow() {
        composeTestRule.onNodeWithTag("export-account-bundle").performScrollTo().performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun `the export section says above its rows that private and secret items are included`() {
        setScreen()

        val notice = composeTestRule.onNodeWithText(SENSITIVITY_NOTICE)
        notice.performScrollTo().assertIsDisplayed()
        val noticeBottom = notice.getUnclippedBoundsInRoot().bottom
        val firstRowTop = composeTestRule.onNodeWithTag("export-account-bundle")
            .getUnclippedBoundsInRoot().top
        assertTrue("$noticeBottom is below $firstRowTop", noticeBottom <= firstRowTop)
        composeTestRule.onNodeWithText("excluded by default", substring = true)
            .assertDoesNotExist()
    }

    @Test
    fun `the account bundle asks first and only the confirm button opens the file picker`() {
        setScreen()

        tapBundleRow()
        composeTestRule.onNodeWithText("Export account bundle?").assertIsDisplayed()
        composeTestRule.onNodeWithText(BUNDLE_WARNING).assertIsDisplayed()
        assertEquals(emptyList<Any?>(), pickers.launched)

        composeTestRule.onNodeWithText("Download bundle").performClick()
        composeTestRule.waitForIdle()

        assertEquals(1, pickers.launched.size)
        assertTrue("${pickers.launched}", pickers.launched.single().toString().endsWith(".json"))
        composeTestRule.onNodeWithText("Export account bundle?").assertDoesNotExist()
    }

    @Test
    fun `cancelling the account bundle never opens the file picker`() {
        setScreen()

        tapBundleRow()
        composeTestRule.onNodeWithText("Cancel").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Export account bundle?").assertDoesNotExist()
        assertEquals(emptyList<Any?>(), pickers.launched)
    }

    @Test
    fun `the vCard export runs at once without a confirmation`() {
        coEvery { exportRepository.exportContactsVcf(any()) } returns
            Result.success("vcf".toByteArray())
        setScreen()

        composeTestRule.onNodeWithText("Export vCard 4.0").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Export account bundle?").assertDoesNotExist()
        coVerify(exactly = 1) { exportRepository.exportContactsVcf(any()) }
    }

    @Test
    fun `restore from bundle is hidden on a remote profile`() {
        setScreen()

        composeTestRule.onNodeWithText("Restore from bundle").assertDoesNotExist()
    }

    @Test
    fun `restore from bundle is offered on an empty local profile and navigates`() {
        coEvery { contactRepository.listContacts(limit = 1) } returns
            Result.success(
                com.mycorrhizal.crm.domain.repository.ContactsPage(emptyList(), null, 1, null)
            )
        backupStatus.value = BundleBackupStatus(isLocalProfile = true)
        var navigated = false
        setScreen(onRestoreBundle = { navigated = true })
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(
            "Restore from bundle"
        ).performScrollTo().assertIsDisplayed().performClick()

        assertTrue(navigated)
    }

    @Test
    fun `restore from bundle is hidden on a local profile that already has contacts`() {
        coEvery { contactRepository.listContacts(limit = 1) } returns Result.success(
            com.mycorrhizal.crm.domain.repository.ContactsPage(
                listOf(com.mycorrhizal.crm.model.network.ContactSummary(id = 1)),
                null,
                1,
                null
            )
        )
        backupStatus.value = BundleBackupStatus(isLocalProfile = true)
        setScreen()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Restore from bundle").assertDoesNotExist()
    }

    private fun unsentRow(shown: UnsentSummary?) {
        summary.value = shown
        setScreen()
        composeTestRule.waitForIdle()
    }

    private fun says(vararg lines: String) {
        composeTestRule.onNodeWithTag("unsent-items").assertIsDisplayed()
        lines.forEach { composeTestRule.onNodeWithText(it, substring = true).assertExists() }
    }

    @Test
    fun `a Local profile has no unsent items row`() {
        unsentRow(null)

        composeTestRule.onNodeWithTag("unsent-items").assertDoesNotExist()
    }

    @Test
    fun `with nothing waiting a server profile still has the row`() {
        unsentRow(UnsentSummary())

        says("Unsent Items", "No unsent notes or activities")
    }

    @Test
    fun `losses already seen keep the row, which says nothing is unsent`() {
        unsentRow(UnsentSummary(losses = 2))

        says("Unsent Items", "No unsent notes or activities")
        composeTestRule.onNodeWithText("possible", substring = true).assertDoesNotExist()
    }

    @Test
    fun `it counts what is waiting`() {
        unsentRow(UnsentSummary(unsent = 3))

        says("3 waiting on this phone")
        composeTestRule.onNodeWithText("possible", substring = true).assertDoesNotExist()
    }

    @Test
    fun `it adds the losses not yet seen`() {
        unsentRow(UnsentSummary(unsent = 1, losses = 4, unseenLosses = 2))

        says("1 waiting on this phone", "2 possible losses")
    }

    @Test
    fun `an unopenable database says so`() {
        unsentRow(UnsentSummary(available = false))

        says("Unsent items cannot be opened")
    }

    @Test
    fun `the row opens the unsent items`() {
        var opened = 0
        summary.value = UnsentSummary(unsent = 1)
        setScreen(onUnsentItems = { opened++ })

        composeTestRule.onNodeWithTag("unsent-items").performClick()

        assertEquals(1, opened)
    }

    private companion object {
        const val SENSITIVITY_NOTICE =
            "This is a complete backup, so it also includes items you marked private or secret, " +
                "and relationships still awaiting your confirmation — each labelled in the file. " +
                "To hand a copy to someone else, use the vCard or JSContact export instead, " +
                "which leaves sensitive fields out unless you opt in."
        const val BUNDLE_WARNING =
            "The bundle is a full-fidelity backup. It includes everything you marked private or " +
                "secret, and relationships still awaiting your confirmation, readable in one " +
                "unencrypted file. Keep it somewhere safe and do not share it. To give a copy to " +
                "someone else, use the vCard or JSContact export instead. File attachments are " +
                "not included."
    }

    // Issue #4602: the row says it opens something, and a loss is not neutral grey.
    @Test
    fun `the unsent row has a chevron and shows losses as an error`() {
        val colors = mutableListOf<androidx.compose.ui.graphics.Color>()
        var error = androidx.compose.ui.graphics.Color.Unspecified
        composeTestRule.setContent {
            MycorrhizalTheme {
                error = androidx.compose.material3.MaterialTheme.colorScheme.error
                UnsentItemsRow(
                    summary = UnsentSummary(losses = 1, unseenLosses = 1),
                    onClick = {}
                )
            }
        }
        composeTestRule.onNodeWithTag("unsent-items-chevron", useUnmergedTree = true)
            .assertExists()
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        composeTestRule.onNodeWithText("1 possible loss", useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult]
            .action?.invoke(results)
        colors += results.single().layoutInput.style.color
        assertEquals(listOf(error), colors)
    }

    @Test
    fun `a loading button shows a spinner the size of its icon`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ExportRow(
                    labelRes = com.mycorrhizal.crm.ui.R.string.data_export_csv,
                    exporting = true,
                    onClick = {}
                )
            }
        }
        composeTestRule.onNode(
            hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate),
            useUnmergedTree = true
        ).assertHeightIsEqualTo(18.dp)
    }

    // Issue #4603: TalkBack's heading navigation reaches each section.
    @Test
    fun `the section titles are headings`() {
        setScreen()
        listOf("Export", "Relationships", "Addresses").forEach { title ->
            composeTestRule.onNode(hasText(title) and isHeading()).assertExists()
        }
    }
}
