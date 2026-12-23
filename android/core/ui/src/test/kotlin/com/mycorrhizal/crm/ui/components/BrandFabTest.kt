package com.mycorrhizal.crm.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.Icon
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #3876: a screen can disable its create FAB while its list is read-only offline. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrandFabTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `a disabled BrandFab is announced disabled and does not fire`() {
        var clicks = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                BrandFab(onClick = { clicks++ }, enabled = false) {
                    Icon(Icons.Outlined.Add, contentDescription = "Add")
                }
            }
        }

        composeTestRule.onNodeWithContentDescription("Add")
            .assertIsNotEnabled()
            .performClick()
        assertEquals(0, clicks)
    }
}
