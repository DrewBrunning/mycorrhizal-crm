package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.model.network.AcceptHouseholdSuggestionInput
import com.mycorrhizal.crm.model.network.Address
import com.mycorrhizal.crm.model.network.AddressHouseholdSuggestion
import com.mycorrhizal.crm.model.network.AddressSuggestionsResponse
import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressInput
import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressMember
import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressResponse
import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressSensitiveSource
import com.mycorrhizal.crm.model.network.DismissHouseholdSuggestionInput
import com.mycorrhizal.crm.model.network.Household
import com.mycorrhizal.crm.model.network.HouseholdApplyModes
import com.mycorrhizal.crm.model.network.HouseholdApplyOutcomes
import com.mycorrhizal.crm.model.network.HouseholdMember
import com.mycorrhizal.crm.model.network.HouseholdMemberInput
import com.mycorrhizal.crm.model.network.HouseholdTypes
import com.mycorrhizal.crm.model.network.RelationshipEdge
import com.mycorrhizal.crm.model.network.RelationshipEdgeTypes
import com.mycorrhizal.crm.model.network.SuggestRelationshipsResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HouseholdRepositoryImplTest {

    private lateinit var db: AppDatabase
    private lateinit var apiClient: ApiClient
    private lateinit var repository: HouseholdRepositoryImpl

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        apiClient = mockk()
        repository = HouseholdRepositoryImpl(
            apiClient,
            db.cachedHouseholdDao(),
            db.cachedHouseholdMemberDao(),
            CacheSessionGuard()
        )
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun `suggestRelationships maps the suggested edges from the response`() = runTest {
        val edge = RelationshipEdge(
            id = "e1",
            sourceId = "u1",
            targetId = "u2",
            type = RelationshipEdgeTypes.SPOUSE_OF,
            status = "suggested"
        )
        coEvery { apiClient.suggestHouseholdRelationships("h1") } returns Result.success(
            SuggestRelationshipsResponse(
                message = "Relationship suggestions generated",
                householdId = "h1",
                suggestedEdges = listOf(edge),
                total = 1
            )
        )

        val result = repository.suggestRelationships("h1")

        assertTrue(result.isSuccess)
        assertEquals(listOf("e1"), result.getOrThrow().map { it.id })
    }

    @Test
    fun `suggestRelationships failure propagates`() = runTest {
        coEvery { apiClient.suggestHouseholdRelationships("h1") } returns Result.failure(
            ApiError.Client(404, "Household not found")
        )

        val result = repository.suggestRelationships("h1")

        assertTrue(result.isFailure)
    }

    @Test
    fun `suggestAddressHouseholds maps the suggestions from the response`() = runTest {
        coEvery { apiClient.suggestAddressHouseholds() } returns Result.success(
            AddressSuggestionsResponse(
                suggestions = listOf(
                    AddressHouseholdSuggestion(
                        addressHash = "ah1",
                        memberHash = "mh1",
                        memberVCardUids = listOf("u1", "u2")
                    )
                ),
                total = 1
            )
        )

        val result = repository.suggestAddressHouseholds()

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().size)
        assertEquals(listOf("u1", "u2"), result.getOrThrow()[0].memberVCardUids)
    }

    @Test
    fun `acceptAddressSuggestion upserts the household into the cache and returns it`() = runTest {
        val household = Household(
            id = "h9",
            name = "Alice & Bob",
            type = HouseholdTypes.FAMILY_UNIT
        )
        coEvery { apiClient.acceptHouseholdSuggestion(any()) } returns Result.success(household)

        val result = repository.acceptAddressSuggestion(
            AcceptHouseholdSuggestionInput(memberVCardUids = listOf("u1", "u2"))
        )

        assertTrue(result.isSuccess)
        assertEquals("h9", result.getOrThrow().id)
        assertEquals("Alice & Bob", db.cachedHouseholdDao().getById("h9")?.name)
    }

    @Test
    fun `acceptAddressSuggestion failure leaves the cache untouched`() = runTest {
        coEvery { apiClient.acceptHouseholdSuggestion(any()) } returns Result.failure(
            ApiError.Client(409, "already in a household")
        )

        val result = repository.acceptAddressSuggestion(
            AcceptHouseholdSuggestionInput(memberVCardUids = listOf("u1", "u2"))
        )

        assertTrue(result.isFailure)
        assertNull(db.cachedHouseholdDao().getById("h9"))
    }

    @Test
    fun `dismissAddressSuggestion delegates to the api client`() = runTest {
        coEvery { apiClient.dismissHouseholdSuggestion(any()) } returns Result.success(Unit)

        val result = repository.dismissAddressSuggestion(
            DismissHouseholdSuggestionInput(memberVCardUids = listOf("u1", "u2"))
        )

        assertTrue(result.isSuccess)
    }

    @Test
    fun `addMember normalizes a null role to an empty string on the wire`() = runTest {
        val member = HouseholdMember(id = 1, householdId = "h1", memberVCardUid = "u1")
        coEvery { apiClient.addHouseholdMember("h1", any()) } returns Result.success(member)

        repository.addMember("h1", "u1", null)

        val inputSlot = slot<HouseholdMemberInput>()
        io.mockk.coVerify { apiClient.addHouseholdMember("h1", capture(inputSlot)) }
        assertEquals("", inputSlot.captured.role)
    }

    @Test
    fun `updateMember normalizes a null role to an empty string on the wire`() = runTest {
        coEvery { apiClient.updateHouseholdMember("h1", "u1", any()) } returns Result.success(Unit)
        coEvery { apiClient.getHousehold("h1") } returns Result.success(
            com.mycorrhizal.crm.model.network.HouseholdDetailResponse(
                household = Household(id = "h1", name = "Home", type = HouseholdTypes.FAMILY_UNIT),
                members = emptyList()
            )
        )

        repository.updateMember("h1", "u1", null)

        val inputSlot = slot<HouseholdMemberInput>()
        io.mockk.coVerify { apiClient.updateHouseholdMember("h1", "u1", capture(inputSlot)) }
        assertEquals("", inputSlot.captured.role)
    }

    // Issue #3172: update always states the address — set it, or clear it with an explicit null.
    @Test
    fun `update sends the edited address`() = runTest {
        val address = com.mycorrhizal.crm.model.network.Address(
            components = listOf(
                com.mycorrhizal.crm.model.network.AddressComponent(
                    kind = "locality",
                    value = "Leeds"
                )
            )
        )
        coEvery { apiClient.updateHousehold("h1", any()) } returns
            Result.success(Household(id = "h1", name = "Home", address = address))

        val result = repository.update("h1", "Home", HouseholdTypes.FAMILY_UNIT, address)

        assertEquals(address, result.getOrThrow().address)
        val slot = slot<com.mycorrhizal.crm.model.network.HouseholdInput>()
        io.mockk.coVerify { apiClient.updateHousehold("h1", capture(slot)) }
        assertEquals(address, slot.captured.address)
        assertEquals(false, slot.captured.clearAddress)
    }

    @Test
    fun `update with no address clears it`() = runTest {
        coEvery { apiClient.updateHousehold("h1", any()) } returns
            Result.success(Household(id = "h1", name = "Home"))

        repository.update("h1", "Home", HouseholdTypes.FAMILY_UNIT, null)

        val slot = slot<com.mycorrhizal.crm.model.network.HouseholdInput>()
        io.mockk.coVerify { apiClient.updateHousehold("h1", capture(slot)) }
        assertNull(slot.captured.address)
        assertEquals(true, slot.captured.clearAddress)
    }

    @Test
    fun `create sends the address when given and omits it otherwise`() = runTest {
        val address = com.mycorrhizal.crm.model.network.Address(full = "1 High St")
        coEvery { apiClient.createHousehold(any()) } returns
            Result.success(Household(id = "h2", name = "Flat"))

        repository.create("Flat", HouseholdTypes.ROOMMATES, address)
        repository.create("Flat", HouseholdTypes.ROOMMATES)

        val slots = mutableListOf<com.mycorrhizal.crm.model.network.HouseholdInput>()
        io.mockk.coVerify(exactly = 2) { apiClient.createHousehold(capture(slots)) }
        assertEquals(address, slots[0].address)
        assertNull(slots[1].address)
        assertEquals(false, slots[1].clearAddress)
    }

    @Test
    fun `listForMember groups the member rows under their household`() = runTest {
        coEvery {
            apiClient.listHouseholds(
                cursor = null,
                limit = 100,
                includeMembers = true,
                memberVcardUid = "u1"
            )
        } returns Result.success(
            com.mycorrhizal.crm.model.network.HouseholdsPage(
                households = listOf(Household(id = "h1", name = "Home"), Household(id = "h2")),
                members = listOf(
                    HouseholdMember(
                        id = 1,
                        householdId = "h1",
                        memberVCardUid = "u1",
                        role = "adult"
                    ),
                    HouseholdMember(id = 2, householdId = "h1", memberVCardUid = "u2"),
                    HouseholdMember(id = 3, householdId = "h2", memberVCardUid = "u1")
                )
            )
        )

        val result = repository.listForMember("u1").getOrThrow()

        assertEquals(listOf("h1", "h2"), result.map { it.household.id })
        assertEquals(listOf("u1", "u2"), result[0].members.map { it.memberVCardUid })
        assertEquals(listOf("u1"), result[1].members.map { it.memberVCardUid })
    }

    // Issue #3853: the Android client for the household apply-address endpoint.
    @Test
    fun `applyAddress forwards mode dryRun and acknowledgeSensitive and returns the response`() =
        runTest {
            val response = ApplyHouseholdAddressResponse(
                dryRun = false,
                mode = HouseholdApplyModes.REPLACE_HOME,
                sensitiveSource = ApplyHouseholdAddressSensitiveSource(
                    triggered = true,
                    memberVCardUids = listOf("u1")
                ),
                members = listOf(
                    ApplyHouseholdAddressMember(
                        memberVCardUid = "u1",
                        outcome = HouseholdApplyOutcomes.REPLACED,
                        revision = "r1",
                        previousAddress = Address(full = "1 Old Rd")
                    )
                )
            )
            coEvery { apiClient.applyHouseholdAddress("h1", any()) } returns
                Result.success(response)

            val revisions = mapOf("u1" to "r1")
            val result = repository.applyAddress(
                householdId = "h1",
                mode = HouseholdApplyModes.REPLACE_HOME,
                dryRun = false,
                acknowledgeSensitive = true,
                memberRevisions = revisions
            )

            assertEquals(response, result.getOrThrow())
            val input = slot<ApplyHouseholdAddressInput>()
            coVerify { apiClient.applyHouseholdAddress("h1", capture(input)) }
            assertEquals(HouseholdApplyModes.REPLACE_HOME, input.captured.mode)
            assertEquals(false, input.captured.dryRun)
            assertEquals(true, input.captured.acknowledgeSensitive)
            assertEquals(revisions, input.captured.memberRevisions)
            assertNull(input.captured.memberVCardUids)
        }

    @Test
    fun `applyAddress propagates the server refusal unchanged`() = runTest {
        coEvery { apiClient.applyHouseholdAddress("h1", any()) } returns
            Result.failure(ApiError.Client(409, "sensitive"))

        val result = repository.applyAddress("h1", HouseholdApplyModes.FILL_EMPTY, true, false)

        assertTrue(result.isFailure)
        assertEquals("sensitive", result.exceptionOrNull()?.message)
    }

    @Test
    fun `applyAddress defaults to a fill_empty dry run`() = runTest {
        coEvery { apiClient.applyHouseholdAddress("h1", any()) } returns Result.success(
            ApplyHouseholdAddressResponse()
        )

        val result = repository.applyAddress("h1")

        assertTrue(result.isSuccess)
        val input = slot<ApplyHouseholdAddressInput>()
        coVerify { apiClient.applyHouseholdAddress("h1", capture(input)) }
        assertEquals(HouseholdApplyModes.FILL_EMPTY, input.captured.mode)
        assertEquals(true, input.captured.dryRun)
        assertEquals(false, input.captured.acknowledgeSensitive)
        assertNull(input.captured.memberRevisions)
    }

    @Test
    fun `same-session list, detail and delete responses still update the mirror`() = runTest {
        val household = com.mycorrhizal.crm.model.network.Household(id = "h1", name = "Home")
        val member = com.mycorrhizal.crm.model.network.HouseholdMember(
            id = 1,
            householdId = "h1",
            memberVCardUid = "u1"
        )
        io.mockk.coEvery { apiClient.listHouseholds(any(), any(), any(), any()) } returns
            Result.success(
                com.mycorrhizal.crm.model.network.HouseholdsPage(households = listOf(household))
            )
        io.mockk.coEvery { apiClient.getHousehold("h1") } returns Result.success(
            com.mycorrhizal.crm.model.network.HouseholdDetailResponse(
                household = household,
                members = listOf(member)
            )
        )
        io.mockk.coEvery { apiClient.deleteHousehold("h1") } returns Result.success(Unit)

        repository.list(null, 25)
        assertEquals(listOf("Home"), db.cachedHouseholdDao().getAll().map { it.name })

        repository.getWithMembers("h1")
        assertEquals(1, db.cachedHouseholdMemberDao().getByHouseholdId("h1").size)

        repository.delete("h1")
        assertEquals(0, db.cachedHouseholdDao().getAll().size)
        assertEquals(0, db.cachedHouseholdMemberDao().getByHouseholdId("h1").size)
    }
}
