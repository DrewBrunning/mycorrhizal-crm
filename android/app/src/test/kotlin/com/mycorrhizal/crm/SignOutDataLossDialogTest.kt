package com.mycorrhizal.crm

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.DataLossPrompt
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Issue #4326. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SignOutDataLossDialogTest {

    @get:Rule
    val rule = createComposeRule()

    private val choices = mutableListOf<DataLossChoice>()

    @Test
    fun `using this device only names that action`() {
        rule.setContent {
            MycorrhizalTheme {
                LocalOnlyDataLossDialog(DataLossPrompt(DataAtRisk(0, 1, 0))) { choices += it }
            }
        }

        rule.onNodeWithText("Use on this device only").assertIsNotEnabled()
        rule.onNodeWithText("Cancel").performClick()

        assertEquals(listOf(DataLossChoice.Cancel), choices)
    }
}
