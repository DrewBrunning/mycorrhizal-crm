package com.mycorrhizal.crm.feature.imports

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.model.network.ImportRowIssue
import com.mycorrhizal.crm.model.network.ImportRowPreview
import com.mycorrhizal.crm.model.network.SourceImportIssue
import com.mycorrhizal.crm.model.network.SourceImportPreviewResponse
import com.mycorrhizal.crm.model.network.SourceImportResult
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #1264: each step of the restore flow renders real content (reachability proof). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BundleRestoreScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        uiState: BundleRestoreUiState,
        onConfirm: () -> Unit = {},
        onDone: () -> Unit = {},
        onBack: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                BundleRestoreScreenContent(
                    uiState = uiState,
                    onConfirm = onConfirm,
                    onDone = onDone,
                    onBack = onBack
                )
            }
        }
    }

    private fun reviewState(loss: List<SourceImportIssue> = emptyList()) = BundleRestoreUiState(
        step = BundleRestoreStep.REVIEW,
        preview = SourceImportPreviewResponse(
            sessionId = "s1",
            rows = listOf(
                ImportRowPreview(
                    rowIndex = 0,
                    parsedContact = mapOf("firstname" to "Ada", "lastname" to "Lovelace"),
                    suggestedAction = "add"
                )
            ),
            totalRows = 1,
            validRows = 1,
            lossReport = loss
        ),
        rowActions = mapOf(0 to "add")
    )

    @Test
    fun `pick step offers the file chooser`() {
        setContent(BundleRestoreUiState(step = BundleRestoreStep.PICK))

        composeTestRule.onNodeWithText("Restore from Bundle").assertIsDisplayed()
        composeTestRule.onNodeWithTag("bundle-restore-pick").assertIsDisplayed()
        composeTestRule.onNodeWithText("Choose bundle file").assertIsDisplayed()
    }

    @Test
    fun `working step shows the progress message`() {
        setContent(BundleRestoreUiState(step = BundleRestoreStep.WORKING, isImporting = true))

        composeTestRule.onNodeWithTag("bundle-restore-working").assertIsDisplayed()
    }

    @Test
    fun `review step renders the rows and no loss notice when nothing is lost`() {
        setContent(reviewState())

        composeTestRule.onNodeWithText("Ada Lovelace").assertIsDisplayed()
        composeTestRule.onNodeWithTag("bundle-restore-loss").assertDoesNotExist()
    }

    @Test
    fun `review step surfaces the loss report count`() {
        setContent(
            reviewState(
                loss = listOf(SourceImportIssue(message = "a"), SourceImportIssue(message = "b"))
            )
        )

        composeTestRule.onNodeWithText("2 items cannot be restored exactly").assertIsDisplayed()
    }

    @Test
    fun `review step itemizes the loss report by category with record and message`() {
        setContent(
            reviewState(
                loss = listOf(
                    SourceImportIssue("Grace", "", "skipped", "Note skipped"),
                    SourceImportIssue("Ada", "photo", "lossy", "Photo dropped")
                )
            )
        )

        composeTestRule.onNodeWithTag("bundle-restore-loss-group-lossy").assertIsDisplayed()
        composeTestRule.onNodeWithText("Photo dropped").assertDoesNotExist()
        composeTestRule.onNodeWithTag("bundle-restore-loss-group-lossy").performClick()
        composeTestRule.onNodeWithText("Photo dropped").assertIsDisplayed()
        composeTestRule.onNodeWithText("Ada · photo").assertIsDisplayed()
        composeTestRule.onNodeWithText("Note skipped").assertDoesNotExist()
    }

    @Test
    fun `confirming from the review step invokes the callback`() {
        var confirmed = 0
        setContent(reviewState(), onConfirm = { confirmed++ })

        composeTestRule.onNodeWithText("Apply decisions (1)").performClick()

        assertEquals(1, confirmed)
    }

    @Test
    fun `result step shows the counts and Done finishes`() {
        var done = 0
        setContent(
            BundleRestoreUiState(
                step = BundleRestoreStep.RESULT,
                result = SourceImportResult(created = 5, updated = 1, skipped = 2)
            ),
            onDone = { done++ }
        )

        composeTestRule.onNodeWithText(
            "Restored: 5 created, 1 updated, 2 skipped"
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Done").performClick()

        assertEquals(1, done)
    }

    // Issue #2464/#2210: the skipped/failed reasons the backend now returns are itemized.
    @Test
    fun `the result step lists skipped rows with their reasons`() {
        setContent(
            BundleRestoreUiState(
                step = BundleRestoreStep.RESULT,
                result = SourceImportResult(
                    created = 3,
                    skipped = 1,
                    issues = listOf(
                        ImportRowIssue(
                            row = 4,
                            name = "Ada",
                            status = "skipped",
                            reason = "already exists"
                        )
                    )
                )
            )
        )

        composeTestRule.onNodeWithText("Row 4 · Ada").assertIsDisplayed()
        composeTestRule.onNodeWithText("Skipped: already exists").assertIsDisplayed()
    }

    @Test
    fun `an error message surfaces as a snackbar`() {
        setContent(BundleRestoreUiState(errorText = "Restore failed"))

        composeTestRule.onNodeWithText("Restore failed").assertIsDisplayed()
    }

    // Issue #4211: onCleared() owns the cancel, however the screen is left, so it is sent once.
    @Test
    fun `the app-bar back button only navigates and leaves the cancel to the ViewModel`() {
        val viewModel = mockk<BundleRestoreViewModel>(relaxed = true)
        every { viewModel.uiState } returns MutableStateFlow(reviewState())
        var backs = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                BundleRestoreScreen(onBack = { backs++ }, onDone = {}, viewModel = viewModel)
            }
        }

        composeTestRule.onNodeWithContentDescription("Back").performClick()

        assertEquals(1, backs)
        verify(exactly = 0) { viewModel.cancel() }
    }
}
