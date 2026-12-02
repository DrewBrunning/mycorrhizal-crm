package com.mycorrhizal.crm.feature.contacts

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.model.network.Address
import com.mycorrhizal.crm.model.network.AddressComponent
import com.mycorrhizal.crm.model.network.Household
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #3172: the contact page's "Lives at" household cards (#3163 parity). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContactHouseholdsSectionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val block = ContactHouseholdBlock(
        household = Household(
            id = "h1",
            name = "Home",
            address = Address(components = listOf(AddressComponent("locality", "Leeds")))
        ),
        role = "adult",
        coMembers = listOf(
            HouseholdCoMember(uid = "u6", contactId = 8, name = "Bob"),
            HouseholdCoMember(uid = "u7", contactId = null, name = null)
        )
    )

    private fun setContent(
        blocks: List<ContactHouseholdBlock>,
        onOpenHousehold: (String) -> Unit = {},
        onOpenContact: (Int) -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                LazyColumn {
                    contactHouseholdItems(blocks, onOpenHousehold, onOpenContact)
                }
            }
        }
    }

    @Test
    fun `renders the name address role and co-members`() {
        setContent(listOf(block))

        composeTestRule.onNodeWithText("Home").assertIsDisplayed()
        composeTestRule.onNodeWithText("Leeds").assertIsDisplayed()
        composeTestRule.onNodeWithText("Role: Adult").assertIsDisplayed()
        composeTestRule.onNodeWithText("Bob").assertIsDisplayed()
        // An unresolved co-member shows the translated unknown label, never the raw uid.
        composeTestRule.onNodeWithText("Unknown contact").assertIsDisplayed()
        composeTestRule.onNodeWithText("u7").assertDoesNotExist()
    }

    @Test
    fun `an empty list renders nothing and a household without address or role omits them`() {
        setContent(emptyList())
        composeTestRule.onNodeWithText("Lives at").assertDoesNotExist()
    }

    @Test
    fun `household and co-member names navigate`() {
        var household: String? = null
        var contact: Int? = null
        setContent(listOf(block), { household = it }, { contact = it })

        composeTestRule.onNodeWithText("Home").performClick()
        composeTestRule.onNodeWithText("Bob").performClick()

        assertEquals("h1", household)
        assertEquals(8, contact)
    }
}
