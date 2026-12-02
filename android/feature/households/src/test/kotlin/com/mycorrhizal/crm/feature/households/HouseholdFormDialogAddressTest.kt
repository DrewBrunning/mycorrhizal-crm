package com.mycorrhizal.crm.feature.households

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mycorrhizal.crm.model.network.Address
import com.mycorrhizal.crm.model.network.AddressComponent
import com.mycorrhizal.crm.model.network.HouseholdTypes
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #3172: the household dialog edits the single shared address (#3163). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HouseholdFormDialogAddressTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val leeds = Address(
        components = listOf(AddressComponent(kind = "locality", value = "Leeds"))
    )

    private fun setContent(
        initialAddress: Address?,
        onConfirm: (String, String, Address?) -> Unit = { _, _, _ -> },
        onDismiss: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                HouseholdFormDialog(
                    title = "Edit household",
                    initialName = "Home",
                    initialType = HouseholdTypes.FAMILY_UNIT,
                    initialAddress = initialAddress,
                    confirmLabel = "Save",
                    onConfirm = onConfirm,
                    onDismiss = onDismiss
                )
            }
        }
    }

    @Test
    fun `a household without an address offers add and saves null untouched`() {
        var saved: Address? = leeds
        setContent(initialAddress = null, onConfirm = { _, _, a -> saved = a })

        composeTestRule.onNodeWithText("Add address").assertExists()
        composeTestRule.onNodeWithText("Remove address").assertDoesNotExist()
        composeTestRule.onNodeWithText("Save").performClick()

        assertNull(saved)
    }

    @Test
    fun `an existing address is shown and saved back unchanged`() {
        var saved: Address? = null
        setContent(initialAddress = leeds, onConfirm = { _, _, a -> saved = a })

        composeTestRule.onNodeWithText("Leeds").assertExists()
        composeTestRule.onNodeWithText("Save").performClick()

        assertEquals(leeds, saved)
    }

    @Test
    fun `remove address saves null`() {
        var saved: Address? = leeds
        setContent(initialAddress = leeds, onConfirm = { _, _, a -> saved = a })

        composeTestRule.onNodeWithText("Remove address").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Add address").assertExists()

        composeTestRule.onNodeWithText("Save").performClick()
        assertNull(saved)
    }

    @Test
    fun `an added but empty address is saved as no address`() {
        var saved: Address? = leeds
        setContent(initialAddress = null, onConfirm = { _, _, a -> saved = a })

        composeTestRule.onNodeWithText("Add address").performClick()
        composeTestRule.onNodeWithText("Save").performClick()

        assertNull(saved)
    }
}
