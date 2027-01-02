package com.mycorrhizal.crm.feature.timeline

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContactSearchFieldTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    // Issue #4601.
    @Test
    fun `a search result row is at least 48dp tall`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactSearchField(
                    query = "da",
                    results = listOf(ContactSummary(id = 9, firstname = "Dana")),
                    loading = false,
                    onQueryChange = {},
                    onPick = {},
                    labelRes = R.string.contact_kind
                )
            }
        }
        composeTestRule.onNodeWithText("Dana").assertHeightIsAtLeast(48.dp)
    }
}
