package com.mycorrhizal.crm.feature.contacts

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.mycorrhizal.crm.model.network.PaperlessDocument
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaperlessDocumentPickerScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        documents: List<PaperlessDocument> = emptyList(),
        loading: Boolean = false,
        onSelect: (PaperlessDocument) -> Unit = {},
        onDismiss: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                PaperlessDocumentPickerDialog(
                    documents = documents,
                    loading = loading,
                    onSelect = onSelect,
                    onDismiss = onDismiss
                )
            }
        }
    }

    @Test
    fun `renders the search box and each document's title and file name`() {
        setContent(
            documents = listOf(
                PaperlessDocument(id = 1, title = "Lease", fileName = "lease.pdf")
            )
        )

        composeTestRule.onNodeWithText("Link a Paperless document").assertIsDisplayed()
        composeTestRule.onNodeWithText("Search documents").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lease").assertIsDisplayed()
        composeTestRule.onNodeWithText("lease.pdf").assertIsDisplayed()
    }

    @Test
    fun `searching filters the document list client-side`() {
        setContent(
            documents = listOf(
                PaperlessDocument(id = 1, title = "Lease"),
                PaperlessDocument(id = 2, title = "Invoice")
            )
        )

        composeTestRule.onNodeWithText("Search documents").performTextInput("Inv")

        composeTestRule.onNodeWithText("Invoice").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lease").assertDoesNotExist()
    }

    @Test
    fun `tapping a document selects it`() {
        var selected: PaperlessDocument? = null
        val lease = PaperlessDocument(id = 1, title = "Lease")
        setContent(documents = listOf(lease), onSelect = { selected = it })

        composeTestRule.onNodeWithText("Lease").performClick()

        assertEquals(lease, selected)
    }

    @Test
    fun `an untitled document falls back to a labelled title`() {
        setContent(
            documents = listOf(PaperlessDocument(id = 7, title = null, fileName = "scan.pdf"))
        )

        composeTestRule.onNodeWithText("Untitled document").assertIsDisplayed()
        composeTestRule.onNodeWithText("scan.pdf").assertIsDisplayed()
    }

    @Test
    fun `no matches explains the empty filtered list`() {
        setContent(documents = listOf(PaperlessDocument(id = 1, title = "Lease")))

        composeTestRule.onNodeWithText("Search documents").performTextInput("zzz")

        composeTestRule.onNodeWithText("No matching documents").assertIsDisplayed()
    }

    @Test
    fun `cancel dismisses the dialog`() {
        var dismissed = 0
        setContent(onDismiss = { dismissed++ })

        composeTestRule.onNodeWithText("Cancel").performClick()

        assertEquals(1, dismissed)
    }
}
