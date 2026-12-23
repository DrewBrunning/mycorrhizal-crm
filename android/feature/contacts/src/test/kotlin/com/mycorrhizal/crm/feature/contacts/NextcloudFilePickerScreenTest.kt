package com.mycorrhizal.crm.feature.contacts

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.model.network.WebDAVItem
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NextcloudFilePickerScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        browsePath: String = "/",
        items: List<WebDAVItem> = emptyList(),
        loading: Boolean = false,
        onEnterDir: (String) -> Unit = {},
        onSelect: (WebDAVItem) -> Unit = {},
        onDismiss: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NextcloudFilePickerDialog(
                    browsePath = browsePath,
                    browseItems = items,
                    loading = loading,
                    onEnterDir = onEnterDir,
                    onSelect = onSelect,
                    onDismiss = onDismiss
                )
            }
        }
    }

    @Test
    fun `renders the picker title and the folder's entries`() {
        setContent(
            items = listOf(
                WebDAVItem(name = "Photos", path = "/Photos", type = "dir"),
                WebDAVItem(name = "lease.pdf", path = "/lease.pdf", type = "file", size = 2048)
            )
        )

        composeTestRule.onNodeWithText("Link a Nextcloud file").assertIsDisplayed()
        composeTestRule.onNodeWithText("Photos").assertIsDisplayed()
        composeTestRule.onNodeWithText("lease.pdf").assertIsDisplayed()
        composeTestRule.onNodeWithText("2.0 KB").assertIsDisplayed()
    }

    @Test
    fun `tapping a directory enters it and tapping a file selects it`() {
        var entered: String? = null
        var selected: WebDAVItem? = null
        val folder = WebDAVItem(name = "Photos", path = "/Photos", type = "dir")
        val file = WebDAVItem(name = "lease.pdf", path = "/lease.pdf", type = "file")
        setContent(
            items = listOf(folder, file),
            onEnterDir = { entered = it },
            onSelect = { selected = it }
        )

        composeTestRule.onNodeWithText("Photos").performClick()
        composeTestRule.onNodeWithText("lease.pdf").performClick()

        assertEquals("/Photos", entered)
        assertEquals(file, selected)
    }

    @Test
    fun `a non-root folder offers Back to its parent`() {
        var entered: String? = null
        setContent(
            browsePath = "/Photos/2026",
            onEnterDir = { entered = it }
        )

        composeTestRule.onNodeWithText("Back").performClick()

        assertEquals("/Photos", entered)
    }

    @Test
    fun `an empty folder explains itself`() {
        setContent()

        composeTestRule.onNodeWithText("This folder is empty").assertIsDisplayed()
    }

    @Test
    fun `cancel dismisses the dialog`() {
        var dismissed = 0
        setContent(onDismiss = { dismissed++ })

        composeTestRule.onNodeWithText("Cancel").performClick()

        assertEquals(1, dismissed)
    }

    @Test
    fun `a dismissed root folder never invokes a selection`() {
        var selected: WebDAVItem? = null
        setContent(onSelect = { selected = it })

        // The root has no Back button, only the cancel action.
        composeTestRule.onNodeWithText("Back").assertDoesNotExist()
        assertNull(selected)
    }
}
