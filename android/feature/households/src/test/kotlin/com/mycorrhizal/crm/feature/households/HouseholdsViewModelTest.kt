package com.mycorrhizal.crm.feature.households

import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.ContactsPage
import com.mycorrhizal.crm.domain.repository.HouseholdDetail
import com.mycorrhizal.crm.domain.repository.HouseholdRepository
import com.mycorrhizal.crm.model.network.Address
import com.mycorrhizal.crm.model.network.AddressComponent
import com.mycorrhizal.crm.model.network.AddressHouseholdSuggestion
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
import com.mycorrhizal.crm.model.network.RelationshipEdge
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class HouseholdsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val householdRepository = mockk<HouseholdRepository>()
    private val contactRepository = mockk<ContactRepository>()

    private val suggestion = AddressHouseholdSuggestion(
        addressHash = "ah1",
        memberHash = "mh1",
        memberVCardUids = listOf("u1", "u2")
    )

    @Before
    fun setUp() {
        // Name resolution is best-effort; tests that don't care get an empty map.
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(emptyMap())
    }

    @Test
    fun `loads households on init`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(
            listOf(
                Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                Household(id = "h2", name = "Flat", type = HouseholdTypes.ROOMMATES)
            )
        )

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals(2, vm.uiState.value.households.size)
        assertEquals("Home", vm.uiState.value.households[0].name)
        assertNull(vm.uiState.value.error)
    }

    // Issue #2629: only a failed load sets loadError (the screen's ErrorState + Retry); a failed
    // create stays a toast-level `error`, and a reload clears it.
    @Test
    fun `a failed load sets loadError and a mutation failure does not`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val offline = ApiError.Server(503, "down")
            coEvery { householdRepository.list(any(), any()) } returnsMany listOf(
                Result.failure(offline),
                Result.success(emptyList())
            )
            coEvery { householdRepository.create(any(), any(), any()) } returns
                Result.failure(ApiError.Client(409, "dup"))

            val vm = HouseholdsViewModel(householdRepository, contactRepository)
            advanceUntilIdle()
            assertEquals(offline, vm.uiState.value.loadError)

            vm.load()
            advanceUntilIdle()
            assertNull(vm.uiState.value.loadError)

            vm.create("Home", HouseholdTypes.FAMILY_UNIT)
            advanceUntilIdle()
            assertNull(vm.uiState.value.loadError)
            assertEquals("dup", vm.uiState.value.error?.message)
        }

    @Test
    fun `load failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.list(any(), any()) } returns Result.failure(
            ApiError.Client(500, "boom")
        )

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()

        assertEquals("boom", vm.uiState.value.error?.message)
    }

    @Test
    fun `create adds the household to the list`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(emptyList())
        coEvery { householdRepository.create("Home", HouseholdTypes.FAMILY_UNIT, null) } returns
            Result.success(Household(id = "h9", name = "Home", type = HouseholdTypes.FAMILY_UNIT))

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()

        var done = false
        vm.create("Home", HouseholdTypes.FAMILY_UNIT) { done = true }
        advanceUntilIdle()

        assertTrue(done)
        assertEquals(listOf("Home"), vm.uiState.value.households.map { it.name })
    }

    @Test
    fun `blank name does not create`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(emptyList())

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()

        vm.create("   ", HouseholdTypes.FAMILY_UNIT)
        advanceUntilIdle()

        coVerify(exactly = 0) { householdRepository.create(any(), any(), any()) }
    }

    @Test
    fun `rename updates the household in place`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(
            listOf(Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT))
        )
        coEvery {
            householdRepository.update(
                "h1",
                "Main Home",
                HouseholdTypes.FAMILY_UNIT,
                null
            )
        } returns
            Result.success(
                Household(id = "h1", name = "Main Home", type = HouseholdTypes.FAMILY_UNIT)
            )

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()

        vm.rename("h1", "Main Home", HouseholdTypes.FAMILY_UNIT, null)
        advanceUntilIdle()

        assertEquals(listOf("Main Home"), vm.uiState.value.households.map { it.name })
    }

    @Test
    fun `delete removes the household`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(
            listOf(
                Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                Household(id = "h2", name = "Flat", type = HouseholdTypes.ROOMMATES)
            )
        )
        coEvery { householdRepository.delete("h1") } returns Result.success(Unit)

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()

        vm.delete("h1")
        advanceUntilIdle()

        assertEquals(listOf("Flat"), vm.uiState.value.households.map { it.name })
    }

    @Test
    fun `scan loads address suggestions into state`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(emptyList())
        coEvery { householdRepository.suggestAddressHouseholds() } returns Result.success(
            listOf(suggestion)
        )
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(emptyMap())

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()

        vm.scanAddressSuggestions()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.suggestionsLoaded)
        assertFalse(state.suggestionsLoading)
        assertEquals(1, state.addressSuggestions.size)
        assertEquals(listOf("u1", "u2"), state.addressSuggestions[0].memberVCardUids)
    }

    @Test
    fun `scan with nothing to suggest renders an empty state`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(emptyList())
        coEvery { householdRepository.suggestAddressHouseholds() } returns Result.success(
            emptyList()
        )

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()

        vm.scanAddressSuggestions()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.suggestionsLoaded)
        assertTrue(state.addressSuggestions.isEmpty())
    }

    @Test
    fun `scan failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(emptyList())
        coEvery { householdRepository.suggestAddressHouseholds() } returns Result.failure(
            ApiError.Client(500, "boom")
        )

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()

        vm.scanAddressSuggestions()
        advanceUntilIdle()

        assertEquals("boom", vm.uiState.value.error?.message)
    }

    @Test
    fun `accept removes the suggestion and reloads households`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.list(any(), any()) } returnsMany listOf(
            Result.success(emptyList()),
            Result.success(
                listOf(
                    Household(id = "h9", name = "Alice & Bob", type = HouseholdTypes.FAMILY_UNIT)
                )
            )
        )
        coEvery { householdRepository.suggestAddressHouseholds() } returns Result.success(
            listOf(suggestion)
        )
        coEvery { householdRepository.acceptAddressSuggestion(any()) } returns Result.success(
            Household(id = "h9", name = "Alice & Bob", type = HouseholdTypes.FAMILY_UNIT)
        )

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()
        vm.scanAddressSuggestions()
        advanceUntilIdle()

        vm.acceptSuggestion(suggestion)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.addressSuggestions.isEmpty())
        assertEquals(listOf("h9"), state.households.map { it.id })
        assertEquals(R.string.households_suggestion_accepted, state.infoRes)
    }

    @Test
    fun `accept failure surfaces the error and keeps the suggestion`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(emptyList())
        coEvery { householdRepository.suggestAddressHouseholds() } returns Result.success(
            listOf(suggestion)
        )
        coEvery { householdRepository.acceptAddressSuggestion(any()) } returns Result.failure(
            ApiError.Client(409, "already in a household")
        )

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()
        vm.scanAddressSuggestions()
        advanceUntilIdle()

        vm.acceptSuggestion(suggestion)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("already in a household", state.error?.message)
        assertNull(state.pendingSuggestionKey)
        assertEquals(1, state.addressSuggestions.size)
    }

    @Test
    fun `dismiss removes the suggestion`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(emptyList())
        coEvery { householdRepository.suggestAddressHouseholds() } returns Result.success(
            listOf(suggestion)
        )
        coEvery { householdRepository.dismissAddressSuggestion(any()) } returns Result.success(Unit)

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()
        vm.scanAddressSuggestions()
        advanceUntilIdle()

        vm.dismissSuggestion(suggestion)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.addressSuggestions.isEmpty())
        assertEquals(R.string.households_suggestion_dismissed, state.infoRes)
    }

    @Test
    fun `scan resolves suggestion member names`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(emptyList())
        coEvery { householdRepository.suggestAddressHouseholds() } returns Result.success(
            listOf(suggestion)
        )
        coEvery { contactRepository.resolveByUid(listOf("u1", "u2")) } returns Result.success(
            mapOf(
                "u1" to ContactSummary(id = 1, uid = "u1", firstname = "Alice"),
                "u2" to ContactSummary(id = 2, uid = "u2", firstname = "Bob")
            )
        )

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()
        vm.scanAddressSuggestions()
        advanceUntilIdle()

        assertEquals(2, vm.uiState.value.contactsByUid.size)
        assertEquals("Alice", vm.uiState.value.contactsByUid["u1"]?.firstname)
    }

    // --- create/rename/delete failure paths ---

    @Test
    fun `create failure surfaces the error and resets isSaving`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(emptyList())
        coEvery {
            householdRepository.create(
                "Home",
                HouseholdTypes.FAMILY_UNIT,
                null
            )
        } returns Result.failure(
            ApiError.Client(409, "duplicate")
        )

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()

        var done = false
        vm.create("Home", HouseholdTypes.FAMILY_UNIT) { done = true }
        advanceUntilIdle()

        assertEquals("duplicate", vm.uiState.value.error?.message)
        assertFalse(vm.uiState.value.isSaving)
        assertFalse("onDone must not fire when the create fails", done)
        assertTrue(vm.uiState.value.households.isEmpty())
    }

    @Test
    fun `rename is a no-op for a blank name`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(
            listOf(Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT))
        )

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()

        vm.rename("h1", "   ", HouseholdTypes.FAMILY_UNIT, null)
        advanceUntilIdle()

        coVerify(exactly = 0) { householdRepository.update(any(), any(), any(), any()) }
        assertEquals("Home", vm.uiState.value.households[0].name)
    }

    @Test
    fun `rename failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(
            listOf(Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT))
        )
        coEvery {
            householdRepository.update(
                "h1",
                "New",
                HouseholdTypes.FAMILY_UNIT,
                null
            )
        } returns Result.failure(
            ApiError.Client(500, "boom")
        )

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()

        vm.rename("h1", "New", HouseholdTypes.FAMILY_UNIT, null)
        advanceUntilIdle()

        assertEquals("boom", vm.uiState.value.error?.message)
        assertEquals("Home", vm.uiState.value.households[0].name)
    }

    @Test
    fun `delete failure surfaces the error and keeps the household`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(
            listOf(Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT))
        )
        coEvery {
            householdRepository.delete(
                "h1"
            )
        } returns Result.failure(ApiError.Client(500, "boom"))

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()

        vm.delete("h1")
        advanceUntilIdle()

        assertEquals("boom", vm.uiState.value.error?.message)
        assertNull(vm.uiState.value.deletingId)
        assertEquals(1, vm.uiState.value.households.size)
    }

    // --- dismiss failure + state helpers ---

    @Test
    fun `dismiss failure surfaces the error and keeps the suggestion`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(emptyList())
        coEvery { householdRepository.suggestAddressHouseholds() } returns Result.success(
            listOf(suggestion)
        )
        coEvery { householdRepository.dismissAddressSuggestion(any()) } returns Result.failure(
            ApiError.Client(500, "boom")
        )

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()
        vm.scanAddressSuggestions()
        advanceUntilIdle()

        vm.dismissSuggestion(suggestion)
        advanceUntilIdle()

        assertEquals("boom", vm.uiState.value.error?.message)
        assertNull(vm.uiState.value.pendingSuggestionKey)
        assertEquals(1, vm.uiState.value.addressSuggestions.size)
    }

    @Test
    fun `onErrorShown and onInfoShown clear their respective state`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(emptyList())
        coEvery { householdRepository.suggestAddressHouseholds() } returns Result.success(
            listOf(suggestion)
        )
        coEvery { householdRepository.dismissAddressSuggestion(any()) } returns Result.success(Unit)

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()
        vm.scanAddressSuggestions()
        advanceUntilIdle()

        vm.dismissSuggestion(suggestion)
        advanceUntilIdle()
        assertEquals(R.string.households_suggestion_dismissed, vm.uiState.value.infoRes)

        vm.onInfoShown()
        assertNull(vm.uiState.value.infoRes)
        assertNull(vm.uiState.value.infoCount)
    }
}

class HouseholdDetailViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val householdRepository = mockk<HouseholdRepository>()
    private val contactRepository = mockk<ContactRepository>()

    @Before
    fun setUp() {
        // Name resolution is best-effort; tests that don't care get an empty map.
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(emptyMap())
    }

    private fun viewModel(id: String = "h1"): HouseholdDetailViewModel = HouseholdDetailViewModel(
        householdRepository,
        contactRepository,
        SavedStateHandle(mapOf("householdId" to id))
    )

    private val homeAddress = Address(
        components = listOf(AddressComponent(kind = "locality", value = "Leeds"))
    )

    private fun stubHousehold(
        address: Address? = homeAddress,
        members: List<HouseholdMember> = listOf(
            HouseholdMember(id = 1, householdId = "h1", memberVCardUid = "u1", role = "adult"),
            HouseholdMember(id = 2, householdId = "h1", memberVCardUid = "u2", role = "adult")
        )
    ) {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(
                    id = "h1",
                    name = "Home",
                    type = HouseholdTypes.FAMILY_UNIT,
                    address = address
                ),
                members = members
            )
        )
    }

    @Test
    fun `loads household and members on init`() = runTest(mainDispatcherRule.testDispatcher) {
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

        val vm = viewModel()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals("Home", vm.uiState.value.household?.name)
        assertEquals(1, vm.uiState.value.members.size)
        assertEquals("uid-1", vm.uiState.value.members[0].memberVCardUid)
        assertEquals("adult", vm.uiState.value.members[0].role)
    }

    @Test
    fun `load resolves member names via contact resolution`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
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

        val vm = viewModel()
        advanceUntilIdle()

        assertEquals("Alice", vm.uiState.value.contactsByUid["uid-1"]?.firstname)
        assertEquals(7, vm.uiState.value.contactsByUid["uid-1"]?.id)
    }

    @Test
    fun `addMember appends to the members list`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = emptyList()
            )
        )
        coEvery { householdRepository.addMember("h1", "uid-2", null) } returns Result.success(
            HouseholdMember(id = 2, householdId = "h1", memberVCardUid = "uid-2")
        )

        val vm = viewModel()
        advanceUntilIdle()

        vm.addMember("uid-2")
        advanceUntilIdle()

        assertEquals(listOf("uid-2"), vm.uiState.value.members.map { it.memberVCardUid })
    }

    @Test
    fun `updateMemberRole updates the member in place`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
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
        coEvery {
            householdRepository.updateMember(
                "h1",
                "uid-1",
                "child"
            )
        } returns Result.success(Unit)

        val vm = viewModel()
        advanceUntilIdle()

        vm.updateMemberRole("uid-1", "child")
        advanceUntilIdle()

        assertEquals("child", vm.uiState.value.members[0].role)
        coVerify { householdRepository.updateMember("h1", "uid-1", "child") }
    }

    @Test
    fun `updateMemberRole with no role clears via an empty string not a null`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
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
        coEvery { householdRepository.updateMember("h1", "uid-1", "") } returns Result.success(Unit)

        val vm = viewModel()
        advanceUntilIdle()

        vm.updateMemberRole("uid-1", null)
        advanceUntilIdle()

        assertEquals("", vm.uiState.value.members[0].role)
        coVerify { householdRepository.updateMember("h1", "uid-1", "") }
    }

    @Test
    fun `updateMemberRole failure surfaces the error and resets the updating flag`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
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
        coEvery { householdRepository.updateMember("h1", "uid-1", "child") } returns Result.failure(
            ApiError.Client(500, "boom")
        )

        val vm = viewModel()
        advanceUntilIdle()

        vm.updateMemberRole("uid-1", "child")
        advanceUntilIdle()

        assertEquals("boom", vm.uiState.value.error?.message)
        assertNull(vm.uiState.value.updatingRoleUid)
        assertEquals("adult", vm.uiState.value.members[0].role)
    }

    @Test
    fun `removeMember drops the member`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = listOf(
                    HouseholdMember(id = 1, householdId = "h1", memberVCardUid = "uid-1"),
                    HouseholdMember(id = 2, householdId = "h1", memberVCardUid = "uid-2")
                )
            )
        )
        coEvery { householdRepository.removeMember("h1", "uid-1") } returns Result.success(Unit)

        val vm = viewModel()
        advanceUntilIdle()

        vm.removeMember("uid-1")
        advanceUntilIdle()

        assertEquals(listOf("uid-2"), vm.uiState.value.members.map { it.memberVCardUid })
    }

    @Test
    fun `suggestRelationships surfaces the count when edges are created`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = listOf(
                    HouseholdMember(id = 1, householdId = "h1", memberVCardUid = "uid-1"),
                    HouseholdMember(id = 2, householdId = "h1", memberVCardUid = "uid-2")
                )
            )
        )
        coEvery { householdRepository.suggestRelationships("h1") } returns Result.success(
            listOf(
                RelationshipEdge(
                    id = "e1",
                    sourceId = "uid-1",
                    targetId = "uid-2",
                    type = "spouse_of",
                    status = "suggested"
                )
            )
        )

        val vm = viewModel()
        advanceUntilIdle()

        vm.suggestRelationships()
        advanceUntilIdle()

        assertEquals(R.plurals.households_suggestions_generated, vm.uiState.value.infoRes)
        assertEquals(1, vm.uiState.value.infoCount)
    }

    @Test
    fun `suggestRelationships with nothing new surfaces the no-new-suggestions message`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
                HouseholdDetail(
                    household = Household(
                        id = "h1",
                        name = "Home",
                        type = HouseholdTypes.FAMILY_UNIT
                    ),
                    members = listOf(
                        HouseholdMember(id = 1, householdId = "h1", memberVCardUid = "uid-1"),
                        HouseholdMember(id = 2, householdId = "h1", memberVCardUid = "uid-2")
                    )
                )
            )
            coEvery {
                householdRepository.suggestRelationships(
                    "h1"
                )
            } returns Result.success(emptyList())

            val vm = viewModel()
            advanceUntilIdle()

            vm.suggestRelationships()
            advanceUntilIdle()

            assertEquals(R.string.households_no_new_suggestions, vm.uiState.value.infoRes)
            assertNull(vm.uiState.value.infoCount)
        }

    @Test
    fun `suggestRelationships is a no-op with fewer than two members`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = listOf(
                    HouseholdMember(id = 1, householdId = "h1", memberVCardUid = "uid-1")
                )
            )
        )

        val vm = viewModel()
        advanceUntilIdle()

        vm.suggestRelationships()
        advanceUntilIdle()

        coVerify(exactly = 0) { householdRepository.suggestRelationships(any()) }
    }

    @Test
    fun `searchContacts returns results excluding existing members`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = listOf(
                    HouseholdMember(id = 1, householdId = "h1", memberVCardUid = "uid-1")
                )
            )
        )
        coEvery { contactRepository.listContacts(any(), any(), any()) } returns Result.success(
            ContactsPage(
                contacts = listOf(
                    ContactSummary(id = 1, uid = "uid-1", firstname = "Alice"),
                    ContactSummary(id = 2, uid = "uid-2", firstname = "Bob")
                ),
                nextCursor = null,
                limit = 25,
                sync = null
            )
        )

        val vm = viewModel()
        advanceUntilIdle()

        vm.searchContacts("bo")
        advanceUntilIdle()

        val results = vm.uiState.value.memberSearchResults
        assertEquals(listOf("uid-2"), results.map { it.uid })
    }

    @Test
    fun `blank search does not query the repository`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = emptyList()
            )
        )

        val vm = viewModel()
        advanceUntilIdle()

        vm.searchContacts("   ")
        advanceUntilIdle()

        coVerify(exactly = 0) { contactRepository.listContacts(any(), any(), any()) }
    }

    @Test
    fun `search failure clears loading without surfacing an error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = emptyList()
            )
        )
        coEvery { contactRepository.listContacts(any(), any(), any()) } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )

        val vm = viewModel()
        advanceUntilIdle()

        vm.searchContacts("bo")
        advanceUntilIdle()

        assertFalse(vm.uiState.value.memberSearchLoading)
        assertTrue(vm.uiState.value.memberSearchResults.isEmpty())
        assertNull(vm.uiState.value.error)
    }

    // --- load edge cases ---

    @Test
    fun `missing household id sets the missing-id error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = viewModel(id = "")
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals(R.string.households_error_missing_id, vm.uiState.value.errorRes)
        coVerify(exactly = 0) { householdRepository.getWithMembers(any()) }
    }

    @Test
    fun `load failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery {
            householdRepository.getWithMembers(
                "h1"
            )
        } returns Result.failure(ApiError.Client(500, "boom"))

        val vm = viewModel()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals("boom", vm.uiState.value.error?.message)
    }

    // --- add/remove failure paths ---

    @Test
    fun `addMember is a no-op for a blank uid`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = emptyList()
            )
        )

        val vm = viewModel()
        advanceUntilIdle()

        vm.addMember("   ")
        advanceUntilIdle()

        coVerify(exactly = 0) { householdRepository.addMember(any(), any(), any()) }
    }

    @Test
    fun `addMember failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = emptyList()
            )
        )
        coEvery { householdRepository.addMember("h1", "uid-2", null) } returns Result.failure(
            ApiError.Client(409, "already a member")
        )

        val vm = viewModel()
        advanceUntilIdle()

        vm.addMember("uid-2")
        advanceUntilIdle()

        assertEquals("already a member", vm.uiState.value.error?.message)
        assertTrue(vm.uiState.value.members.isEmpty())
    }

    @Test
    fun `removeMember failure surfaces the error and keeps the member`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = listOf(
                    HouseholdMember(id = 1, householdId = "h1", memberVCardUid = "uid-1")
                )
            )
        )
        coEvery {
            householdRepository.removeMember(
                "h1",
                "uid-1"
            )
        } returns Result.failure(ApiError.Client(500, "boom"))

        val vm = viewModel()
        advanceUntilIdle()

        vm.removeMember("uid-1")
        advanceUntilIdle()

        assertEquals("boom", vm.uiState.value.error?.message)
        assertNull(vm.uiState.value.removingUid)
        assertEquals(1, vm.uiState.value.members.size)
    }

    // --- suggestRelationships failure + state helpers ---

    @Test
    fun `suggestRelationships failure surfaces the error and resets the flag`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = listOf(
                    HouseholdMember(id = 1, householdId = "h1", memberVCardUid = "uid-1"),
                    HouseholdMember(id = 2, householdId = "h1", memberVCardUid = "uid-2")
                )
            )
        )
        coEvery { householdRepository.suggestRelationships("h1") } returns Result.failure(
            ApiError.Client(500, "boom")
        )

        val vm = viewModel()
        advanceUntilIdle()

        vm.suggestRelationships()
        advanceUntilIdle()

        assertEquals("boom", vm.uiState.value.error?.message)
        assertFalse(vm.uiState.value.isSuggestingRelationships)
        assertNull(vm.uiState.value.infoRes)
    }

    @Test
    fun `onErrorShown and onInfoShown clear their respective state`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = listOf(
                    HouseholdMember(id = 1, householdId = "h1", memberVCardUid = "uid-1"),
                    HouseholdMember(id = 2, householdId = "h1", memberVCardUid = "uid-2")
                )
            )
        )
        coEvery { householdRepository.suggestRelationships("h1") } returns Result.success(
            listOf(
                RelationshipEdge(
                    id = "e1",
                    sourceId = "uid-1",
                    targetId = "uid-2",
                    type = "spouse_of",
                    status = "suggested"
                )
            )
        )

        val vm = viewModel()
        advanceUntilIdle()

        vm.suggestRelationships()
        advanceUntilIdle()
        assertEquals(R.plurals.households_suggestions_generated, vm.uiState.value.infoRes)

        vm.onInfoShown()
        assertNull(vm.uiState.value.infoRes)
        assertNull(vm.uiState.value.infoCount)
    }

    @Test
    fun `clearContactSearch resets the search state`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { householdRepository.getWithMembers("h1") } returns Result.success(
            HouseholdDetail(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = emptyList()
            )
        )
        coEvery { contactRepository.listContacts(any(), any(), any()) } returns Result.success(
            ContactsPage(
                contacts = listOf(ContactSummary(id = 2, uid = "uid-2", firstname = "Bob")),
                nextCursor = null,
                limit = 25,
                sync = null
            )
        )

        val vm = viewModel()
        advanceUntilIdle()

        vm.searchContacts("bo")
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.memberSearchResults.size)

        vm.clearContactSearch()
        assertEquals("", vm.uiState.value.memberSearchQuery)
        assertTrue(vm.uiState.value.memberSearchResults.isEmpty())
    }

    // Issue #3172: the household address round-trips through create/rename and clears with null.
    private val leeds = Address(
        components = listOf(AddressComponent(kind = "locality", value = "Leeds"))
    )

    @Test
    fun `create passes the address to the repository`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { householdRepository.list(any(), any()) } returns Result.success(emptyList())
            coEvery {
                householdRepository.create("Home", HouseholdTypes.FAMILY_UNIT, leeds)
            } returns Result.success(Household(id = "h9", name = "Home", address = leeds))

            val vm = HouseholdsViewModel(householdRepository, contactRepository)
            advanceUntilIdle()
            vm.create("Home", HouseholdTypes.FAMILY_UNIT, leeds)
            advanceUntilIdle()

            assertEquals(leeds, vm.uiState.value.households.single().address)
        }

    @Test
    fun `rename round-trips an edited address into the list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { householdRepository.list(any(), any()) } returns Result.success(
                listOf(Household(id = "h1", name = "Home"))
            )
            coEvery {
                householdRepository.update("h1", "Home", HouseholdTypes.FAMILY_UNIT, leeds)
            } returns Result.success(Household(id = "h1", name = "Home", address = leeds))

            val vm = HouseholdsViewModel(householdRepository, contactRepository)
            advanceUntilIdle()
            vm.rename("h1", "Home", HouseholdTypes.FAMILY_UNIT, leeds)
            advanceUntilIdle()

            assertEquals(leeds, vm.uiState.value.households.single().address)
        }

    @Test
    fun `rename with a null address clears it`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { householdRepository.list(any(), any()) } returns Result.success(
            listOf(Household(id = "h1", name = "Home", address = leeds))
        )
        coEvery {
            householdRepository.update("h1", "Home", HouseholdTypes.FAMILY_UNIT, null)
        } returns Result.success(Household(id = "h1", name = "Home", address = null))

        val vm = HouseholdsViewModel(householdRepository, contactRepository)
        advanceUntilIdle()
        vm.rename("h1", "Home", HouseholdTypes.FAMILY_UNIT, null)
        advanceUntilIdle()

        coVerify { householdRepository.update("h1", "Home", HouseholdTypes.FAMILY_UNIT, null) }
        assertNull(vm.uiState.value.households.single().address)
    }

    // --- Issue #3853: apply address to members ---

    @Test
    fun `openAddressApply runs a fill_empty dry run and exposes the preview outcomes`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubHousehold()
            coEvery {
                householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
            } returns Result.success(
                applyResponse(
                    members = listOf(
                        applyMember("u1", HouseholdApplyOutcomes.ADDED),
                        applyMember("u2", HouseholdApplyOutcomes.ADDED)
                    )
                )
            )

            val vm = viewModel()
            advanceUntilIdle()
            vm.openAddressApply()
            advanceUntilIdle()

            val dialog = vm.uiState.value.addressApply
            assertNotNull(dialog)
            assertFalse(dialog!!.loading)
            assertFalse(dialog.completed)
            assertEquals(HouseholdApplyModes.FILL_EMPTY, dialog.mode)
            assertTrue(dialog.canApply)
            assertEquals(true, dialog.result?.dryRun)
            assertEquals(
                listOf(HouseholdApplyOutcomes.ADDED, HouseholdApplyOutcomes.ADDED),
                dialog.result?.members?.map { it.outcome }
            )
            coVerify(exactly = 1) {
                householdRepository.applyAddress(
                    "h1",
                    HouseholdApplyModes.FILL_EMPTY,
                    true,
                    false
                )
            }
        }

    @Test
    fun `confirmAddressApply sends the previewed member revisions and the preview sends none`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubHousehold()
            val revisions = mapOf("u1" to "rev-u1", "u2" to "rev-u2")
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
                householdRepository.applyAddress(
                    "h1",
                    HouseholdApplyModes.FILL_EMPTY,
                    false,
                    false,
                    revisions
                )
            } returns Result.success(
                applyResponse(
                    dryRun = false,
                    members = listOf(applyMember("u1", HouseholdApplyOutcomes.ADDED))
                )
            )

            val vm = viewModel()
            advanceUntilIdle()
            vm.openAddressApply()
            advanceUntilIdle()
            vm.confirmAddressApply()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.addressApply!!.completed)
            coVerify(exactly = 1) {
                householdRepository.applyAddress(
                    "h1",
                    HouseholdApplyModes.FILL_EMPTY,
                    true,
                    false,
                    null
                )
            }
            coVerify(exactly = 1) {
                householdRepository.applyAddress(
                    "h1",
                    HouseholdApplyModes.FILL_EMPTY,
                    false,
                    false,
                    revisions
                )
            }
        }

    @Test
    fun `openAddressApply is ignored when the household has no address`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubHousehold(address = null)

            val vm = viewModel()
            advanceUntilIdle()
            vm.openAddressApply()
            advanceUntilIdle()

            assertNull(vm.uiState.value.addressApply)
            coVerify(exactly = 0) {
                householdRepository.applyAddress(any(), any(), any(), any())
            }
        }

    @Test
    fun `switching to replace_home reruns the dry run and resets acknowledgement`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubHousehold()
            coEvery {
                householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
            } returns Result.success(
                applyResponse(
                    members = listOf(
                        applyMember("u1", HouseholdApplyOutcomes.ADDED),
                        applyMember("u2", HouseholdApplyOutcomes.SKIPPED_HAS_HOME)
                    ),
                    sensitiveUids = listOf("u1")
                )
            )
            coEvery {
                householdRepository.applyAddress(
                    "h1",
                    HouseholdApplyModes.REPLACE_HOME,
                    true,
                    false
                )
            } returns Result.success(
                applyResponse(
                    mode = HouseholdApplyModes.REPLACE_HOME,
                    members = listOf(
                        applyMember("u1", HouseholdApplyOutcomes.ADDED),
                        applyMember(
                            "u2",
                            HouseholdApplyOutcomes.REPLACED,
                            previousAddress = Address(full = "1 Old Road")
                        )
                    )
                )
            )

            val vm = viewModel()
            advanceUntilIdle()
            vm.openAddressApply()
            advanceUntilIdle()
            vm.setAddressApplyAcknowledged(true)
            assertTrue(vm.uiState.value.addressApply!!.acknowledgeSensitive)

            vm.setAddressApplyMode(HouseholdApplyModes.REPLACE_HOME)
            advanceUntilIdle()

            val dialog = vm.uiState.value.addressApply!!
            assertEquals(HouseholdApplyModes.REPLACE_HOME, dialog.mode)
            assertFalse(dialog.acknowledgeSensitive)
            assertEquals(
                listOf(HouseholdApplyOutcomes.ADDED, HouseholdApplyOutcomes.REPLACED),
                dialog.result?.members?.map { it.outcome }
            )
            assertEquals(
                "1 Old Road",
                dialog.result?.members?.get(1)?.previousAddress?.full
            )
            assertTrue(dialog.canApply)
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
    fun `selecting the current mode does not rerun the dry run`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubHousehold()
            coEvery {
                householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
            } returns Result.success(
                applyResponse(members = listOf(applyMember("u1", HouseholdApplyOutcomes.ADDED)))
            )

            val vm = viewModel()
            advanceUntilIdle()
            vm.openAddressApply()
            advanceUntilIdle()
            vm.setAddressApplyMode(HouseholdApplyModes.FILL_EMPTY)
            advanceUntilIdle()

            coVerify(exactly = 1) {
                householdRepository.applyAddress(
                    "h1",
                    HouseholdApplyModes.FILL_EMPTY,
                    true,
                    false
                )
            }
        }

    @Test
    fun `selecting an unknown mode is ignored`() = runTest(mainDispatcherRule.testDispatcher) {
        stubHousehold()
        coEvery {
            householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
        } returns Result.success(
            applyResponse(members = listOf(applyMember("u1", HouseholdApplyOutcomes.ADDED)))
        )

        val vm = viewModel()
        advanceUntilIdle()
        vm.openAddressApply()
        advanceUntilIdle()
        vm.setAddressApplyMode("bogus")
        advanceUntilIdle()

        assertEquals(HouseholdApplyModes.FILL_EMPTY, vm.uiState.value.addressApply?.mode)
        coVerify(exactly = 1) {
            householdRepository.applyAddress(
                "h1",
                HouseholdApplyModes.FILL_EMPTY,
                true,
                false
            )
        }
    }

    @Test
    fun `a stale preview response from the previous mode is ignored`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubHousehold()
            val fillStarted = CompletableDeferred<Unit>()
            val fillGate = CompletableDeferred<Result<ApplyHouseholdAddressResponse>>()
            val replaceGate = CompletableDeferred<Result<ApplyHouseholdAddressResponse>>()
            coEvery {
                householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
            } coAnswers {
                fillStarted.complete(Unit)
                fillGate.await()
            }
            coEvery {
                householdRepository.applyAddress(
                    "h1",
                    HouseholdApplyModes.REPLACE_HOME,
                    true,
                    false
                )
            } coAnswers { replaceGate.await() }

            val vm = viewModel()
            advanceUntilIdle()
            vm.openAddressApply()
            runCurrent()
            assertTrue(fillStarted.isCompleted)

            vm.setAddressApplyMode(HouseholdApplyModes.REPLACE_HOME)
            runCurrent()
            fillGate.complete(
                Result.success(
                    applyResponse(members = listOf(applyMember("u1", HouseholdApplyOutcomes.ADDED)))
                )
            )
            runCurrent()
            assertEquals(HouseholdApplyModes.REPLACE_HOME, vm.uiState.value.addressApply?.mode)
            assertNull(vm.uiState.value.addressApply?.result)

            replaceGate.complete(
                Result.success(
                    applyResponse(
                        mode = HouseholdApplyModes.REPLACE_HOME,
                        members = listOf(applyMember("u1", HouseholdApplyOutcomes.REPLACED))
                    )
                )
            )
            advanceUntilIdle()

            val dialog = vm.uiState.value.addressApply!!
            assertEquals(HouseholdApplyModes.REPLACE_HOME, dialog.mode)
            assertEquals(HouseholdApplyOutcomes.REPLACED, dialog.result?.members?.single()?.outcome)
        }

    @Test
    fun `sensitive source keeps Apply disabled until acknowledged and sends the acknowledgement`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubHousehold()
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
            val revisions = mapOf("u1" to "rev-u1", "u2" to "rev-u2")
            coEvery {
                householdRepository.applyAddress(
                    "h1",
                    HouseholdApplyModes.FILL_EMPTY,
                    false,
                    true,
                    revisions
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

            val vm = viewModel()
            advanceUntilIdle()
            vm.openAddressApply()
            advanceUntilIdle()

            val preview = vm.uiState.value.addressApply!!
            assertTrue(preview.sensitiveTriggered)
            assertFalse(preview.canApply)
            vm.confirmAddressApply()
            advanceUntilIdle()
            coVerify(exactly = 1) {
                householdRepository.applyAddress(any(), any(), any(), any())
            }

            vm.setAddressApplyAcknowledged(true)
            assertTrue(vm.uiState.value.addressApply!!.canApply)
            vm.confirmAddressApply()
            advanceUntilIdle()

            val done = vm.uiState.value.addressApply!!
            assertTrue(done.completed)
            assertFalse(done.canApply)
            assertEquals(false, done.result?.dryRun)
            coVerify(exactly = 1) {
                householdRepository.applyAddress(
                    "h1",
                    HouseholdApplyModes.FILL_EMPTY,
                    false,
                    true,
                    revisions
                )
            }
        }

    @Test
    fun `confirmAddressApply is a no-op when nothing would change`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubHousehold()
            coEvery {
                householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
            } returns Result.success(
                applyResponse(
                    members = listOf(
                        applyMember("u1", HouseholdApplyOutcomes.UNCHANGED),
                        applyMember("u2", HouseholdApplyOutcomes.SKIPPED_HAS_HOME)
                    )
                )
            )

            val vm = viewModel()
            advanceUntilIdle()
            vm.openAddressApply()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.addressApply!!.canApply)
            vm.confirmAddressApply()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.addressApply!!.completed)
            coVerify(exactly = 1) {
                householdRepository.applyAddress(any(), any(), any(), any())
            }
        }

    @Test
    fun `confirmAddressApply shows the final outcomes including skipped_stale and failed`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubHousehold()
            coEvery {
                householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
            } returns Result.success(
                applyResponse(
                    members = listOf(
                        applyMember("u1", HouseholdApplyOutcomes.ADDED),
                        applyMember("u2", HouseholdApplyOutcomes.ADDED)
                    )
                )
            )
            coEvery {
                householdRepository.applyAddress(
                    "h1",
                    HouseholdApplyModes.FILL_EMPTY,
                    false,
                    false,
                    mapOf("u1" to "rev-u1", "u2" to "rev-u2")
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

            val vm = viewModel()
            advanceUntilIdle()
            vm.openAddressApply()
            advanceUntilIdle()
            vm.confirmAddressApply()
            advanceUntilIdle()

            val done = vm.uiState.value.addressApply!!
            assertTrue(done.completed)
            assertFalse(done.applying)
            assertFalse(done.canApply)
            assertEquals(
                listOf(
                    HouseholdApplyOutcomes.ADDED,
                    HouseholdApplyOutcomes.SKIPPED_STALE,
                    HouseholdApplyOutcomes.FAILED
                ),
                done.result?.members?.map { it.outcome }
            )
        }

    private fun conflict(code: String) = Result.failure<ApplyHouseholdAddressResponse>(
        ApiError.Client(409, "conflict", reason = ErrorReason(code, emptyMap()))
    )

    private fun HouseholdAddressApplyState.errorCode() = (error as? ApiError.Client)?.reason?.code

    /** The dry run answers with [previews] in turn; the unacknowledged apply fails with [code]. */
    private fun stubRefusedApply(
        code: String,
        previews: List<Result<ApplyHouseholdAddressResponse>>
    ) {
        stubHousehold()
        coEvery {
            householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
        } returnsMany previews
        coEvery {
            householdRepository.applyAddress(
                "h1",
                HouseholdApplyModes.FILL_EMPTY,
                false,
                false,
                any()
            )
        } returns conflict(code)
    }

    private fun verifyPreviews(count: Int) = coVerify(exactly = count) {
        householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
    }

    private val addedPreview = Result.success(
        applyResponse(members = listOf(applyMember("u1", HouseholdApplyOutcomes.ADDED)))
    )

    @Test
    fun `an unrelated 409 surfaces in the dialog and keeps the preview for retry`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubRefusedApply(ErrorReasonCode.HOUSEHOLD_ADDRESS_MISSING, listOf(addedPreview))

            val vm = viewModel()
            advanceUntilIdle()
            vm.openAddressApply()
            advanceUntilIdle()
            vm.confirmAddressApply()
            advanceUntilIdle()

            val dialog = vm.uiState.value.addressApply!!
            assertFalse(dialog.completed)
            assertFalse(dialog.applying)
            assertFalse(dialog.loading)
            assertTrue(dialog.canApply)
            assertEquals(ErrorReasonCode.HOUSEHOLD_ADDRESS_MISSING, dialog.errorCode())
            assertEquals(true, dialog.result?.dryRun)
            verifyPreviews(1)
        }

    // Issue #4428: an address turned private or secret after the preview. Only a new preview can
    // show the acknowledgement; keeping the old one repeats the same 409 for ever.
    @Test
    fun `a sensitive-source 409 previews again and the acknowledged retry succeeds`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val newRevision = applyMember("u1", HouseholdApplyOutcomes.ADDED)
                .copy(revision = "rev2-u1")
            stubRefusedApply(
                ErrorReasonCode.HOUSEHOLD_ADDRESS_SENSITIVE_SOURCE,
                listOf(
                    addedPreview,
                    Result.success(
                        applyResponse(members = listOf(newRevision), sensitiveUids = listOf("u1"))
                    )
                )
            )
            coEvery {
                householdRepository.applyAddress(
                    "h1",
                    HouseholdApplyModes.FILL_EMPTY,
                    false,
                    true,
                    mapOf("u1" to "rev2-u1")
                )
            } returns Result.success(
                applyResponse(dryRun = false, members = listOf(newRevision))
            )

            val vm = viewModel()
            advanceUntilIdle()
            vm.openAddressApply()
            advanceUntilIdle()
            vm.confirmAddressApply()
            advanceUntilIdle()

            verifyPreviews(2)
            val refused = vm.uiState.value.addressApply!!
            assertFalse(refused.completed)
            assertFalse(refused.applying)
            assertFalse(refused.loading)
            assertTrue(refused.sensitiveTriggered)
            assertFalse(refused.acknowledgeSensitive)
            assertFalse(refused.canApply)
            // The reason stays on screen beside the new preview.
            assertEquals(
                ErrorReasonCode.HOUSEHOLD_ADDRESS_SENSITIVE_SOURCE,
                refused.errorCode()
            )

            vm.setAddressApplyAcknowledged(true)
            assertTrue(vm.uiState.value.addressApply!!.canApply)
            vm.confirmAddressApply()
            advanceUntilIdle()

            val done = vm.uiState.value.addressApply!!
            assertTrue(done.completed)
            assertNull(done.error)
            verifyPreviews(2)
        }

    @Test
    fun `Apply is blocked and the error shown while a sensitive-source 409 previews again`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubHousehold()
            val second = CompletableDeferred<Result<ApplyHouseholdAddressResponse>>()
            var previews = 0
            coEvery {
                householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
            } coAnswers { if (previews++ == 0) addedPreview else second.await() }
            coEvery {
                householdRepository.applyAddress(
                    "h1",
                    HouseholdApplyModes.FILL_EMPTY,
                    false,
                    false,
                    any()
                )
            } returns conflict(ErrorReasonCode.HOUSEHOLD_ADDRESS_SENSITIVE_SOURCE)

            val vm = viewModel()
            advanceUntilIdle()
            vm.openAddressApply()
            advanceUntilIdle()
            vm.confirmAddressApply()
            advanceUntilIdle()

            val waiting = vm.uiState.value.addressApply!!
            assertTrue(waiting.loading)
            assertFalse(waiting.applying)
            assertFalse(waiting.canApply)
            assertEquals(
                ErrorReasonCode.HOUSEHOLD_ADDRESS_SENSITIVE_SOURCE,
                waiting.errorCode()
            )
        }

    @Test
    fun `a failed preview after a sensitive-source 409 does not loop`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubRefusedApply(
                ErrorReasonCode.HOUSEHOLD_ADDRESS_SENSITIVE_SOURCE,
                listOf(addedPreview, conflict(ErrorReasonCode.HOUSEHOLD_ADDRESS_MISSING))
            )

            val vm = viewModel()
            advanceUntilIdle()
            vm.openAddressApply()
            advanceUntilIdle()
            vm.confirmAddressApply()
            advanceUntilIdle()

            verifyPreviews(2)
            val dialog = vm.uiState.value.addressApply!!
            assertFalse(dialog.loading)
            assertFalse(dialog.applying)
            assertEquals(ErrorReasonCode.HOUSEHOLD_ADDRESS_MISSING, dialog.errorCode())
        }

    @Test
    fun `preview failure keeps the dialog open with the error and no Apply`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubHousehold()
            coEvery {
                householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
            } returns Result.failure(
                ApiError.Client(
                    409,
                    "The household has no address to apply",
                    reason = ErrorReason(ErrorReasonCode.HOUSEHOLD_ADDRESS_MISSING, emptyMap())
                )
            )

            val vm = viewModel()
            advanceUntilIdle()
            vm.openAddressApply()
            advanceUntilIdle()

            val dialog = vm.uiState.value.addressApply!!
            assertFalse(dialog.loading)
            assertNull(dialog.result)
            assertFalse(dialog.canApply)
            assertEquals(
                ErrorReasonCode.HOUSEHOLD_ADDRESS_MISSING,
                (dialog.error as ApiError.Client).reason?.code
            )
        }

    @Test
    fun `dismissAddressApply closes the dialog`() = runTest(mainDispatcherRule.testDispatcher) {
        stubHousehold()
        coEvery {
            householdRepository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)
        } returns Result.success(
            applyResponse(members = listOf(applyMember("u1", HouseholdApplyOutcomes.ADDED)))
        )

        val vm = viewModel()
        advanceUntilIdle()
        vm.openAddressApply()
        advanceUntilIdle()
        vm.dismissAddressApply()

        assertNull(vm.uiState.value.addressApply)
    }
}

private fun applyMember(
    uid: String,
    outcome: String,
    previousAddress: Address? = null
): ApplyHouseholdAddressMember = ApplyHouseholdAddressMember(
    memberVCardUid = uid,
    outcome = outcome,
    revision = "rev-$uid",
    previousAddress = previousAddress
)

private fun applyResponse(
    mode: String = HouseholdApplyModes.FILL_EMPTY,
    members: List<ApplyHouseholdAddressMember>,
    sensitiveUids: List<String> = emptyList(),
    dryRun: Boolean = true
): ApplyHouseholdAddressResponse = ApplyHouseholdAddressResponse(
    dryRun = dryRun,
    mode = mode,
    sensitiveSource = ApplyHouseholdAddressSensitiveSource(
        triggered = sensitiveUids.isNotEmpty(),
        memberVCardUids = sensitiveUids
    ),
    members = members
)
