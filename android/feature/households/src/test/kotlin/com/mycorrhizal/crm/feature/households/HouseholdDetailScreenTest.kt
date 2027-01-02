package com.mycorrhizal.crm.feature.households

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.HouseholdDetail
import com.mycorrhizal.crm.domain.repository.HouseholdRepository
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.model.network.Address
import com.mycorrhizal.crm.model.network.AddressComponent
import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressMember
import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressResponse
import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressSensitiveSource
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.Household
import com.mycorrhizal.crm.model.network.HouseholdApplyModes
import com.mycorrhizal.crm.model.network.HouseholdApplyOutcomes
import com.mycorrhizal.crm.model.network.HouseholdMember
import com.mycorrhizal.crm.model.network.HouseholdTypes
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.WithFontScale
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.LocalServerVersion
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
 * Issue #682: the household detail screen — member rows with resolved names,
 * the role picker, the relationship-suggestion action, and the add-member
 * dialog — had no test coverage. Mounts the real screen against a
 * [HouseholdDetailViewModel] backed by mocked repositories.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HouseholdDetailScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun str(@StringRes res: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(res, *args)

    @Test
    fun `household detail renders the household name and resolved member names`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = listOf(
                    HouseholdMember(
                        id = 1,
                        householdId = "h1",
                        memberVCardUid = "uid-1",
                        role = "adult"
                    )
                )
            )
        )
        coEvery { contactRepository.resolveByUid(listOf("uid-1")) } returns Result.success(
            mapOf("uid-1" to ContactSummary(id = 7, uid = "uid-1", firstname = "Alice"))
        )
        val vm = HouseholdDetailViewModel(
            householdRepository,
            contactRepository,
            SavedStateHandle(mapOf("householdId" to "h1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                HouseholdDetailScreen(
                    onBack = {},
                    onNavigateToContact = {},
                    viewModel = vm
                )
            }
        }

        composeTestRule.onNodeWithText("Home").assertIsDisplayed()
        composeTestRule.onNodeWithText("Alice").assertIsDisplayed()
        // Issue #1768: the remove button announces the name, never the UID.
        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_remove_member_named, "Alice")
        )
            .assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_remove_member_named, "uid-1")
        )
            .assertDoesNotExist()
    }

    // Issue #3172: one address line under the name, omitted when there is none.
    private fun mountDetail(household: Household) {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.getWithMembers("h1") } returns
            Result.success(HouseholdDetail(household = household, members = emptyList()))
        val vm = HouseholdDetailViewModel(
            householdRepository,
            contactRepository,
            SavedStateHandle(mapOf("householdId" to "h1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                HouseholdDetailScreen(onBack = {}, onNavigateToContact = {}, viewModel = vm)
            }
        }
    }

    @Test
    fun `household detail shows the address line when the household has one`() {
        mountDetail(
            Household(
                id = "h1",
                name = "Home",
                address = com.mycorrhizal.crm.model.network.Address(
                    components = listOf(
                        com.mycorrhizal.crm.model.network.AddressComponent("name", "1 High St"),
                        com.mycorrhizal.crm.model.network.AddressComponent("locality", "Leeds")
                    )
                )
            )
        )

        composeTestRule.onNodeWithText("1 High St, Leeds").assertIsDisplayed()
    }

    @Test
    fun `household detail omits the address line when there is none`() {
        mountDetail(Household(id = "h1", name = "Home"))

        composeTestRule.onNodeWithText("Home").assertIsDisplayed()
        composeTestRule.onAllNodesWithText(",", substring = true).assertCountEquals(0)
    }

    @Test
    fun `an unresolvable member falls back to the unknown label`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = listOf(
                    HouseholdMember(id = 1, householdId = "h1", memberVCardUid = "uid-1")
                )
            )
        )
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(emptyMap())
        val vm = HouseholdDetailViewModel(
            householdRepository,
            contactRepository,
            SavedStateHandle(mapOf("householdId" to "h1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                HouseholdDetailScreen(
                    onBack = {},
                    onNavigateToContact = {},
                    viewModel = vm
                )
            }
        }

        composeTestRule.onNodeWithText(str(R.string.contact_unknown))
            .assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_remove_member_named, str(R.string.contact_unknown))
        ).assertIsDisplayed()
    }

    @Test
    fun `household detail has no accessibility violations`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = listOf(
                    HouseholdMember(id = 1, householdId = "h1", memberVCardUid = "uid-1")
                )
            )
        )
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(emptyMap())
        val vm = HouseholdDetailViewModel(
            householdRepository,
            contactRepository,
            SavedStateHandle(mapOf("householdId" to "h1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                HouseholdDetailScreen(
                    onBack = {},
                    onNavigateToContact = {},
                    viewModel = vm
                )
            }
        }

        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `suggest relationships is enabled only with two members`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = emptyList()
            )
        )
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(emptyMap())
        val vm = HouseholdDetailViewModel(
            householdRepository,
            contactRepository,
            SavedStateHandle(mapOf("householdId" to "h1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                HouseholdDetailScreen(
                    onBack = {},
                    onNavigateToContact = {},
                    viewModel = vm
                )
            }
        }

        // With fewer than two members the suggestion action is disabled. "Text everyone" (needs
        // >= 2 resolved phones) stays tappable and says why it cannot send (issue #2630).
        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_suggest_relationships)
        ).assertIsNotEnabled()
        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_text_everyone)
        ).assertIsEnabled().performClick()
        composeTestRule.onNodeWithText(
            "To text everyone, at least two members need a phone number."
        ).assertIsDisplayed()
    }

    @Test
    fun `suggest relationships calls the repository when enabled`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = listOf(
                    HouseholdMember(id = 1, householdId = "h1", memberVCardUid = "uid-1"),
                    HouseholdMember(id = 2, householdId = "h1", memberVCardUid = "uid-2")
                )
            )
        )
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(emptyMap())
        coEvery {
            householdRepository.suggestRelationships(
                "h1"
            )
        } returns Result.success(emptyList())
        val vm = HouseholdDetailViewModel(
            householdRepository,
            contactRepository,
            SavedStateHandle(mapOf("householdId" to "h1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                HouseholdDetailScreen(
                    onBack = {},
                    onNavigateToContact = {},
                    viewModel = vm
                )
            }
        }

        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_suggest_relationships)
        ).performClick()

        coVerify(exactly = 1) { householdRepository.suggestRelationships("h1") }
    }

    @Test
    fun `the add-member dialog opens with search and a disabled add button`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = emptyList()
            )
        )
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(emptyMap())
        val vm = HouseholdDetailViewModel(
            householdRepository,
            contactRepository,
            SavedStateHandle(mapOf("householdId" to "h1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                HouseholdDetailScreen(
                    onBack = {},
                    onNavigateToContact = {},
                    viewModel = vm
                )
            }
        }

        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_add_member)
        ).performClick()

        // The dialog is a search-and-select surface: a search field plus a
        // role picker, with Add gated on a selected contact.
        composeTestRule.onNodeWithText(
            str(R.string.households_member_search)
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText(str(R.string.households_role))
            .assertIsDisplayed()
        composeTestRule.onNodeWithText(str(R.string.action_add))
            .assertIsNotEnabled()
    }

    @Test
    fun `a failed load renders the inline error message`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { householdRepository.getWithMembers("h1") } returns Result.failure(
            ApiError.Client(500, "boom")
        )
        val vm = HouseholdDetailViewModel(
            householdRepository,
            contactRepository,
            SavedStateHandle(mapOf("householdId" to "h1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                HouseholdDetailScreen(
                    onBack = {},
                    onNavigateToContact = {},
                    viewModel = vm
                )
            }
        }
        composeTestRule.waitForIdle()

        assertTrue(
            composeTestRule.onAllNodesWithText("boom").fetchSemanticsNodes().isNotEmpty()
        )
    }

    // --- Issue #3853: apply address to members ---

    private val applyHome = Address(
        components = listOf(AddressComponent("locality", "Leeds"))
    )

    private fun member(id: Int, uid: String) = HouseholdMember(
        id = id,
        householdId = "h1",
        memberVCardUid = uid,
        role = "adult"
    )

    private fun contact(id: Int, uid: String, name: String) = ContactSummary(
        id = id,
        uid = uid,
        firstname = name
    )

    private fun applyMember(uid: String, outcome: String, previousAddress: Address? = null) =
        ApplyHouseholdAddressMember(
            memberVCardUid = uid,
            outcome = outcome,
            revision = "rev-$uid",
            previousAddress = previousAddress
        )

    private fun applyResponse(
        mode: String = HouseholdApplyModes.FILL_EMPTY,
        dryRun: Boolean = true,
        members: List<ApplyHouseholdAddressMember>,
        sensitiveUids: List<String> = emptyList()
    ) = ApplyHouseholdAddressResponse(
        dryRun = dryRun,
        mode = mode,
        sensitiveSource = ApplyHouseholdAddressSensitiveSource(
            triggered = sensitiveUids.isNotEmpty(),
            memberVCardUids = sensitiveUids
        ),
        members = members
    )

    private fun mountApplyScreen(
        householdRepository: HouseholdRepository,
        contactRepository: ContactRepository,
        members: List<HouseholdMember> = listOf(member(1, "u1"), member(2, "u2")),
        contacts: Map<String, ContactSummary> = mapOf(
            "u1" to contact(1, "u1", "Alice"),
            "u2" to contact(2, "u2", "Bob")
        ),
        fontScale: Float? = null,
        version: AppVersion? = null
    ): HouseholdDetailViewModel {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(
                    id = "h1",
                    name = "Home",
                    type = HouseholdTypes.FAMILY_UNIT,
                    address = applyHome
                ),
                members = members
            )
        )
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(contacts)
        val vm = HouseholdDetailViewModel(
            householdRepository,
            contactRepository,
            SavedStateHandle(mapOf("householdId" to "h1"))
        )
        composeTestRule.setContent {
            val screen: @Composable () -> Unit = {
                MycorrhizalTheme {
                    HouseholdDetailScreen(
                        onBack = {},
                        onNavigateToContact = {},
                        viewModel = vm
                    )
                }
            }
            val themed: @Composable () -> Unit = {
                if (version == null) {
                    screen()
                } else {
                    CompositionLocalProvider(LocalServerVersion provides version) { screen() }
                }
            }
            if (fontScale == null) themed() else WithFontScale(fontScale) { themed() }
        }
        return vm
    }

    @Test
    fun `apply address action is shown only when the household has an address`() {
        mountDetail(Household(id = "h1", name = "Home", address = applyHome))
        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_apply_address)
        ).assertIsDisplayed()
    }

    @Test
    fun `apply address action is hidden when the household has no address`() {
        mountDetail(Household(id = "h1", name = "Home"))
        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_apply_address)
        ).assertDoesNotExist()
    }

    @Test
    fun `apply address action is hidden on a server below 1_10_0`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        mountApplyScreen(householdRepository, contactRepository, version = AppVersion(1, 9, 0))

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_apply_address)
        ).assertDoesNotExist()
    }

    @Test
    fun `apply address action is shown on a server at 1_10_0`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        mountApplyScreen(householdRepository, contactRepository, version = AppVersion(1, 10, 0))

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_apply_address)
        ).assertIsDisplayed()
    }

    @Test
    fun `apply address previews Will add then shows Added after Apply`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        val preview = applyResponse(
            members = listOf(
                applyMember("u1", HouseholdApplyOutcomes.ADDED),
                applyMember("u2", HouseholdApplyOutcomes.ADDED)
            )
        )
        val applied = applyResponse(
            dryRun = false,
            members = listOf(
                applyMember("u1", HouseholdApplyOutcomes.ADDED),
                applyMember("u2", HouseholdApplyOutcomes.ADDED)
            )
        )
        coEvery {
            householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
        } returns Result.success(preview)
        coEvery {
            householdRepository.applyAddress(
                "h1",
                HouseholdApplyModes.FILL_EMPTY,
                false,
                false,
                mapOf("u1" to "rev-u1", "u2" to "rev-u2")
            )
        } returns Result.success(applied)
        mountApplyScreen(householdRepository, contactRepository)

        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_apply_address)
        ).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("household-apply-member-u1")
            .assertTextContains("Alice")
            .assertTextContains(str(R.string.households_apply_outcome_added_preview))
        composeTestRule.onNodeWithTag("household-apply-member-u2")
            .assertTextContains("Bob")
            .assertTextContains(str(R.string.households_apply_outcome_added_preview))
        composeTestRule.onNodeWithTag("household-apply-confirm")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("household-apply-member-u1")
            .assertTextContains(str(R.string.households_apply_outcome_added))
        composeTestRule.onNodeWithTag("household-apply-member-u2")
            .assertTextContains(str(R.string.households_apply_outcome_added))
        composeTestRule.onNodeWithTag("household-apply-confirm").assertDoesNotExist()
        composeTestRule.onNodeWithTag("household-apply-done").assertIsDisplayed()
        coVerify(exactly = 1) {
            householdRepository.applyAddress(
                "h1",
                HouseholdApplyModes.FILL_EMPTY,
                false,
                false,
                mapOf("u1" to "rev-u1", "u2" to "rev-u2")
            )
        }
    }

    @Test
    fun `switching to replace_home shows Will replace with the previous address`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery {
            householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
        } returns Result.success(
            applyResponse(
                members = listOf(
                    applyMember("u1", HouseholdApplyOutcomes.ADDED),
                    applyMember("u2", HouseholdApplyOutcomes.SKIPPED_HAS_HOME)
                )
            )
        )
        coEvery {
            householdRepository.applyAddress("h1", HouseholdApplyModes.REPLACE_HOME, true, false)
        } returns Result.success(
            applyResponse(
                mode = HouseholdApplyModes.REPLACE_HOME,
                members = listOf(
                    applyMember("u1", HouseholdApplyOutcomes.ADDED),
                    applyMember(
                        "u2",
                        HouseholdApplyOutcomes.REPLACED,
                        previousAddress = Address(full = "2 Old Lane")
                    )
                )
            )
        )
        mountApplyScreen(householdRepository, contactRepository)

        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_apply_address)
        ).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("household-apply-member-u2")
            .assertTextContains(str(R.string.households_apply_outcome_skipped_has_home))

        composeTestRule.onNodeWithTag("household-apply-mode-replace_home").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("household-apply-member-u2")
            .assertTextContains(str(R.string.households_apply_outcome_replaced_preview))
            .assertTextContains(str(R.string.households_apply_previous_address, "2 Old Lane"))
        composeTestRule.onNodeWithTag("household-apply-confirm").assertIsEnabled()
        coVerify(exactly = 1) {
            householdRepository.applyAddress(
                "h1",
                HouseholdApplyModes.REPLACE_HOME,
                true,
                false
            )
        }
    }

    @Test
    fun `sensitive source requires the acknowledgement before Apply`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery {
            householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
        } returns Result.success(
            applyResponse(
                members = listOf(
                    applyMember("u1", HouseholdApplyOutcomes.ADDED),
                    applyMember("u2", HouseholdApplyOutcomes.ADDED)
                ),
                sensitiveUids = listOf("u1")
            )
        )
        coEvery {
            householdRepository.applyAddress(
                "h1",
                HouseholdApplyModes.FILL_EMPTY,
                false,
                true,
                mapOf("u1" to "rev-u1", "u2" to "rev-u2")
            )
        } returns Result.success(
            applyResponse(
                dryRun = false,
                members = listOf(
                    applyMember("u1", HouseholdApplyOutcomes.ADDED),
                    applyMember("u2", HouseholdApplyOutcomes.ADDED)
                )
            )
        )
        mountApplyScreen(householdRepository, contactRepository)

        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_apply_address)
        ).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(
            str(R.string.households_apply_sensitive_members, "Alice")
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText(
            str(R.string.households_apply_sensitive_ack)
        ).assertIsDisplayed()
        composeTestRule.onNodeWithTag("household-apply-sensitive-ack").assertIsOff()
        composeTestRule.onNodeWithTag("household-apply-confirm").assertIsNotEnabled()

        composeTestRule.onNodeWithTag("household-apply-sensitive-ack").performClick()
        composeTestRule.onNodeWithTag("household-apply-sensitive-ack").assertIsOn()
        composeTestRule.onNodeWithTag("household-apply-confirm")
            .assertIsEnabled()
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("household-apply-done").assertIsDisplayed()
        coVerify(exactly = 1) {
            householdRepository.applyAddress(
                "h1",
                HouseholdApplyModes.FILL_EMPTY,
                false,
                true,
                mapOf("u1" to "rev-u1", "u2" to "rev-u2")
            )
        }
    }

    @Test
    fun `apply dialog is accessible with 48dp targets and announces each outcome`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery {
            householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
        } returns Result.success(
            applyResponse(
                members = listOf(
                    applyMember("u1", HouseholdApplyOutcomes.ADDED),
                    applyMember(
                        "u2",
                        HouseholdApplyOutcomes.REPLACED,
                        previousAddress = Address(full = "2 Old Lane")
                    )
                ),
                sensitiveUids = listOf("u1")
            )
        )
        mountApplyScreen(householdRepository, contactRepository)

        composeTestRule.onNodeWithContentDescription(str(R.string.households_apply_address))
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("household-apply-mode-fill_empty")
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("household-apply-mode-replace_home")
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("household-apply-sensitive-ack")
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("household-apply-confirm")
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("household-apply-cancel")
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("household-apply-member-u1")
            .assertTextContains("Alice")
            .assertTextContains(str(R.string.households_apply_outcome_added_preview))
        composeTestRule.onNodeWithTag("household-apply-member-u2")
            .assertTextContains("Bob")
            .assertTextContains(str(R.string.households_apply_outcome_replaced_preview))
            .assertTextContains(str(R.string.households_apply_previous_address, "2 Old Lane"))
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `final outcomes show skipped stale and failed labels`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        val members = listOf(member(1, "u1"), member(2, "u2"), member(3, "u3"))
        val contacts = mapOf(
            "u1" to contact(1, "u1", "Alice"),
            "u2" to contact(2, "u2", "Bob"),
            "u3" to contact(3, "u3", "Carol")
        )
        coEvery {
            householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
        } returns Result.success(
            applyResponse(
                members = listOf(
                    applyMember("u1", HouseholdApplyOutcomes.ADDED),
                    applyMember("u2", HouseholdApplyOutcomes.ADDED),
                    applyMember("u3", HouseholdApplyOutcomes.ADDED)
                )
            )
        )
        coEvery {
            householdRepository.applyAddress(
                "h1",
                HouseholdApplyModes.FILL_EMPTY,
                false,
                false,
                mapOf("u1" to "rev-u1", "u2" to "rev-u2", "u3" to "rev-u3")
            )
        } returns Result.success(
            applyResponse(
                dryRun = false,
                members = listOf(
                    applyMember("u1", HouseholdApplyOutcomes.ADDED),
                    applyMember("u2", HouseholdApplyOutcomes.SKIPPED_STALE),
                    applyMember("u3", HouseholdApplyOutcomes.FAILED)
                )
            )
        )
        mountApplyScreen(
            householdRepository,
            contactRepository,
            members = members,
            contacts = contacts
        )

        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_apply_address)
        ).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("household-apply-confirm").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("household-apply-member-u1")
            .assertTextContains(str(R.string.households_apply_outcome_added))
        composeTestRule.onNodeWithTag("household-apply-member-u2")
            .assertTextContains(str(R.string.households_apply_outcome_skipped_stale))
        composeTestRule.onNodeWithTag("household-apply-member-u3")
            .assertTextContains(str(R.string.households_apply_outcome_failed))
        composeTestRule.onNodeWithTag("household-apply-done").assertIsDisplayed()
    }

    // Issue #4428: this used to pin an enabled Apply on the old preview, which repeated the 409.
    @Test
    fun `a sensitive-source refusal shows its reason and asks for the acknowledgement`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        val members = listOf(applyMember("u1", HouseholdApplyOutcomes.ADDED))
        coEvery {
            householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
        } returnsMany listOf(
            Result.success(applyResponse(members = members)),
            Result.success(applyResponse(members = members, sensitiveUids = listOf("u1")))
        )
        coEvery {
            householdRepository.applyAddress(
                "h1",
                HouseholdApplyModes.FILL_EMPTY,
                false,
                false,
                mapOf("u1" to "rev-u1")
            )
        } returns Result.failure(
            ApiError.Client(
                409,
                "Applying this household address would replace or copy a private or secret address",
                reason = ErrorReason(
                    ErrorReasonCode.HOUSEHOLD_ADDRESS_SENSITIVE_SOURCE,
                    emptyMap()
                )
            )
        )
        coEvery {
            householdRepository.applyAddress(
                "h1",
                HouseholdApplyModes.FILL_EMPTY,
                false,
                true,
                mapOf("u1" to "rev-u1")
            )
        } returns Result.success(applyResponse(dryRun = false, members = members))
        mountApplyScreen(
            householdRepository,
            contactRepository,
            members = listOf(member(1, "u1")),
            contacts = mapOf("u1" to contact(1, "u1", "Alice"))
        )

        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_apply_address)
        ).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("household-apply-confirm").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(
            str(R.string.error_reason_household_address_sensitive_source)
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("household-apply-done").assertDoesNotExist()
        composeTestRule.onNodeWithTag("household-apply-confirm").assertIsNotEnabled()

        composeTestRule.onNodeWithTag("household-apply-sensitive-ack")
            .performScrollTo()
            .assertIsOff()
            .performClick()
        composeTestRule.onNodeWithTag("household-apply-confirm")
            .assertIsEnabled()
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("household-apply-done").assertIsDisplayed()
    }

    @Test
    fun `cancel closes the apply dialog without applying`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery {
            householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
        } returns Result.success(
            applyResponse(members = listOf(applyMember("u1", HouseholdApplyOutcomes.ADDED)))
        )
        mountApplyScreen(
            householdRepository,
            contactRepository,
            members = listOf(member(1, "u1")),
            contacts = mapOf("u1" to contact(1, "u1", "Alice"))
        )

        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_apply_address)
        ).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("household-apply-cancel").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(str(R.string.households_apply_address))
            .assertDoesNotExist()
        coVerify(exactly = 0) {
            householdRepository.applyAddress(
                "h1",
                HouseholdApplyModes.FILL_EMPTY,
                false,
                false,
                any()
            )
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w640dp-h360dp")
    fun `apply dialog scrolls instead of clipping in landscape at large font`() {
        val householdRepository = mockk<HouseholdRepository>()
        val contactRepository = mockk<ContactRepository>()
        val members = (1..5).map { member(it, "u$it") }
        val contacts = (1..5).associate { index ->
            "u$index" to contact(index, "u$index", "Member $index")
        }
        coEvery {
            householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
        } returns Result.success(
            applyResponse(
                members = members.map {
                    applyMember(it.memberVCardUid, HouseholdApplyOutcomes.ADDED)
                }
            )
        )
        mountApplyScreen(
            householdRepository,
            contactRepository,
            members = members,
            contacts = contacts,
            fontScale = 2f
        )

        composeTestRule.onNodeWithContentDescription(
            str(R.string.households_apply_address)
        ).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("household-apply-done").assertDoesNotExist()
        composeTestRule.onNodeWithTag("household-apply-confirm").assertIsDisplayed()
        composeTestRule.onNodeWithTag("household-apply-cancel").assertIsDisplayed()
        composeTestRule.onNodeWithTag("household-apply-member-u5")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(str(R.string.households_apply_outcome_added_preview))
        composeTestRule.onNodeWithTag("household-apply-confirm").assertIsDisplayed()
    }

    // Issue #4603: a failed address apply is announced.
    @Test
    fun `an apply-address failure is an assertive live region`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                HouseholdAddressApplyDialog(
                    state = HouseholdAddressApplyState(
                        error = ApiError.Client(400, "apply boom")
                    ),
                    contactsByUid = emptyMap(),
                    onModeChange = {},
                    onAcknowledgeChange = {},
                    onApply = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.onNodeWithText("apply boom").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive)
        )
    }
}
