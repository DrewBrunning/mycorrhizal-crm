package com.mycorrhizal.crm.feature.households

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.HouseholdRepository
import com.mycorrhizal.crm.model.network.AddressHouseholdSuggestion
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.Household
import com.mycorrhizal.crm.model.network.HouseholdTypes
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.testing.a11y.assertNoDuplicateContentDescriptions
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #214: mounts the real top-level [HouseholdsScreen] (Scaffold +
 * TopAppBar + FAB included) against a [HouseholdsViewModel] backed by mocked
 * repositories — the same construction [HouseholdsViewModelTest] uses, no
 * Hilt container required — and sweeps it for static a11y invariants.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HouseholdsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun str(@StringRes res: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(res, *args)

    private fun setScreen(darkTheme: Boolean) {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.list(any(), any()) } returns Result.success(
            listOf(
                Household(id = "h1", name = "The Smiths"),
                Household(id = "h2", name = "The Joneses")
            )
        )
        val viewModel = HouseholdsViewModel(householdRepository, contactRepository)

        composeTestRule.setContent {
            MycorrhizalTheme(darkTheme = darkTheme) {
                HouseholdsScreen(onOpenHousehold = {}, viewModel = viewModel)
            }
        }
    }

    @Test
    fun `households screen has no accessibility violations (light)`() {
        setScreen(darkTheme = false)

        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `a household row shows its address line and one without omits it`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.list(any(), any()) } returns Result.success(
            listOf(
                Household(
                    id = "h1",
                    name = "The Smiths",
                    address = com.mycorrhizal.crm.model.network.Address(
                        components = listOf(
                            com.mycorrhizal.crm.model.network.AddressComponent("locality", "Leeds")
                        )
                    )
                ),
                Household(id = "h2", name = "The Joneses")
            )
        )
        val viewModel = HouseholdsViewModel(householdRepository, contactRepository)
        composeTestRule.setContent {
            MycorrhizalTheme { HouseholdsScreen(onOpenHousehold = {}, viewModel = viewModel) }
        }

        composeTestRule.onNodeWithText("Leeds").assertExists()
        composeTestRule.onAllNodesWithText("Leeds").assertCountEquals(1)
    }

    @Test
    fun `row action labels are unique per row`() {
        // #205: two seeded households must not both announce a bare
        // "Rename"/"Delete" — each row's actions carry the household's name.
        setScreen(darkTheme = false)

        composeTestRule.assertNoDuplicateContentDescriptions()
    }

    @Test
    fun `households screen has no accessibility violations (dark)`() {
        setScreen(darkTheme = true)

        composeTestRule.assertAccessibleSemantics()
    }

    // --- Empty/error/suggestion branches of the top-level screen ------------

    private fun setScreenWithList(result: Result<List<Household>>) {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.list(any(), any()) } returns result
        val viewModel = HouseholdsViewModel(householdRepository, contactRepository)

        composeTestRule.setContent {
            MycorrhizalTheme {
                HouseholdsScreen(onOpenHousehold = {}, viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `an empty list renders the empty state`() {
        setScreenWithList(Result.success(emptyList()))

        composeTestRule.onNodeWithText(str(R.string.households_empty)).assertIsDisplayed()
    }

    @Test
    fun `shows the households explanation with a populated list`() {
        setScreen(darkTheme = false)

        composeTestRule
            .onNodeWithText(str(R.string.households_description))
            .assertIsDisplayed()
    }

    @Test
    fun `shows the households explanation with the empty state`() {
        setScreenWithList(Result.success(emptyList()))

        composeTestRule
            .onNodeWithText(str(R.string.households_description))
            .assertIsDisplayed()
    }

    @Test
    fun `a failed load renders the inline error`() {
        setScreenWithList(Result.failure(ApiError.Client(500, "boom")))

        assertTrue(
            composeTestRule.onAllNodesWithText("boom").fetchSemanticsNodes().isNotEmpty()
        )
    }

    // Issue #2629: a failed load is the shared ErrorState (localized reason) with a Retry that
    // re-runs the load; the transient snackbar must not also announce it.
    @Test
    fun `a failed load shows the localized reason with Retry that reloads the households`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.list(any(), any()) } returnsMany listOf(
            Result.failure(
                ApiError.Client(
                    409,
                    "raw-body-not-shown",
                    ErrorReason(ErrorReasonCode.FEED_LIMIT_REACHED, mapOf("max" to 50.0))
                )
            ),
            Result.success(listOf(Household(id = "h1", name = "The Smiths")))
        )
        val viewModel = HouseholdsViewModel(householdRepository, contactRepository)
        composeTestRule.setContent {
            MycorrhizalTheme { HouseholdsScreen(onOpenHousehold = {}, viewModel = viewModel) }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("feed limit reached (maximum 50 active feeds)")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("raw-body-not-shown").assertDoesNotExist()
        composeTestRule.onNodeWithText(str(R.string.households_empty)).assertDoesNotExist()

        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("The Smiths").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
        coVerify(exactly = 2) { householdRepository.list(any(), any()) }
    }

    // The ErrorState is not a toast: a mutation error while it is on screen still toasts, and the
    // ErrorState (with its Retry) stays.
    @Test
    fun `a mutation error still toasts while the load error stays on screen`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.list(any(), any()) } returns
            Result.failure(ApiError.Client(500, "down"))
        coEvery { householdRepository.create(any(), any(), any()) } returns
            Result.failure(ApiError.Client(409, "name-taken"))
        val viewModel = HouseholdsViewModel(householdRepository, contactRepository)
        composeTestRule.setContent {
            MycorrhizalTheme { HouseholdsScreen(onOpenHousehold = {}, viewModel = viewModel) }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("down").assertIsDisplayed()

        composeTestRule.runOnIdle { viewModel.create("Home", HouseholdTypes.FAMILY_UNIT) }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("name-taken").assertIsDisplayed()
        composeTestRule.onNodeWithText("down").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertIsDisplayed()
    }

    // Issue #2629: a failed refresh with households already listed keeps the list and toasts.
    @Test
    fun `a failed refresh keeps the households and toasts the error`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.list(any(), any()) } returnsMany listOf(
            Result.success(listOf(Household(id = "h1", name = "The Smiths"))),
            Result.failure(ApiError.Client(500, "down"))
        )
        val viewModel = HouseholdsViewModel(householdRepository, contactRepository)
        composeTestRule.setContent {
            MycorrhizalTheme { HouseholdsScreen(onOpenHousehold = {}, viewModel = viewModel) }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("The Smiths").assertIsDisplayed()

        composeTestRule.runOnIdle { viewModel.load() }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("down").assertIsDisplayed()
        composeTestRule.onNodeWithText("The Smiths").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
    }

    private fun setScreenWithSuggestions(
        suggestions: List<AddressHouseholdSuggestion>,
        onAccept: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
        resolve: Map<String, ContactSummary> = emptyMap()
    ) {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.list(any(), any()) } returns Result.success(emptyList())
        coEvery { householdRepository.suggestAddressHouseholds() } returns Result.success(
            suggestions
        )
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(resolve)
        coEvery { householdRepository.acceptAddressSuggestion(any()) } returns Result.success(
            Household(id = "h9", name = "Alice & Bob", type = HouseholdTypes.FAMILY_UNIT)
        )
        coEvery { householdRepository.dismissAddressSuggestion(any()) } returns Result.success(Unit)
        val viewModel = HouseholdsViewModel(householdRepository, contactRepository)

        composeTestRule.setContent {
            MycorrhizalTheme {
                HouseholdsScreen(onOpenHousehold = {}, viewModel = viewModel)
            }
        }
        composeTestRule.runOnIdle { viewModel.scanAddressSuggestions() }
        composeTestRule.waitForIdle()
        onAccept?.invoke()
        onDismiss?.invoke()
    }

    @Test
    fun `loaded address suggestions render the header and their cards`() {
        setScreenWithSuggestions(
            listOf(
                AddressHouseholdSuggestion(
                    addressHash = "ah1",
                    memberHash = "mh1",
                    memberVCardUids = listOf("u1", "u2")
                )
            )
        )

        composeTestRule.onNodeWithText(
            str(R.string.households_address_suggestions)
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText(
            str(R.string.households_accept_suggestion)
        ).assertIsDisplayed()
    }

    @Test
    fun `suggestions show resolved member names and Unknown for stragglers`() {
        setScreenWithSuggestions(
            listOf(
                AddressHouseholdSuggestion(
                    addressHash = "ah1",
                    memberHash = "mh1",
                    memberVCardUids = listOf("u1", "u2")
                )
            ),
            resolve = mapOf("u1" to ContactSummary(id = 7, uid = "u1", firstname = "Alice"))
        )

        composeTestRule.onNodeWithText("Alice · ${str(R.string.contact_unknown)}")
            .assertIsDisplayed()
    }

    @Test
    fun `a scan with nothing to suggest renders the suggestion empty state`() {
        setScreenWithSuggestions(emptyList())

        composeTestRule.onNodeWithText(
            str(R.string.households_no_address_suggestions)
        ).assertIsDisplayed()
    }

    @Test
    fun `accepting a suggestion invokes the accept action`() {
        val suggestion = AddressHouseholdSuggestion(
            addressHash = "ah1",
            memberHash = "mh1",
            memberVCardUids = listOf("u1", "u2")
        )
        setScreenWithSuggestions(
            suggestions = listOf(suggestion),
            onAccept = {
                composeTestRule.onNodeWithText(
                    str(R.string.households_accept_suggestion)
                ).performClick()
                composeTestRule.waitForIdle()
            }
        )

        assertTrue(
            composeTestRule.onAllNodesWithText(str(R.string.households_accept_suggestion))
                .fetchSemanticsNodes().isEmpty()
        )
    }

    @Test
    fun `dismissing a suggestion invokes the dismiss action`() {
        val suggestion = AddressHouseholdSuggestion(
            addressHash = "ah1",
            memberHash = "mh1",
            memberVCardUids = listOf("u1", "u2")
        )
        setScreenWithSuggestions(
            suggestions = listOf(suggestion),
            onDismiss = {
                composeTestRule.onNodeWithText(
                    str(R.string.households_dismiss_suggestion)
                ).performClick()
                composeTestRule.waitForIdle()
            }
        )

        assertTrue(
            composeTestRule.onAllNodesWithText(str(R.string.households_dismiss_suggestion))
                .fetchSemanticsNodes().isEmpty()
        )
    }
}
