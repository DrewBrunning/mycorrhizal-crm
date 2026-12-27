package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CachedHousehold
import com.mycorrhizal.crm.data.local.CachedHouseholdDao
import com.mycorrhizal.crm.data.local.CachedHouseholdMember
import com.mycorrhizal.crm.data.local.CachedHouseholdMemberDao
import com.mycorrhizal.crm.domain.repository.HouseholdDetail
import com.mycorrhizal.crm.domain.repository.HouseholdRepository
import com.mycorrhizal.crm.domain.repository.MemberHousehold
import com.mycorrhizal.crm.model.network.AcceptHouseholdSuggestionInput
import com.mycorrhizal.crm.model.network.Address
import com.mycorrhizal.crm.model.network.AddressHouseholdSuggestion
import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressInput
import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressResponse
import com.mycorrhizal.crm.model.network.DismissHouseholdSuggestionInput
import com.mycorrhizal.crm.model.network.Household
import com.mycorrhizal.crm.model.network.HouseholdInput
import com.mycorrhizal.crm.model.network.HouseholdMember
import com.mycorrhizal.crm.model.network.HouseholdMemberInput
import com.mycorrhizal.crm.model.network.RelationshipEdge
import com.mycorrhizal.crm.network.ApiClient
import javax.inject.Inject

/**
 * Online-first household access. Writes go to the server; successful responses
 * are mirrored into the Room cache. Membership join rows hard-delete.
 */
class HouseholdRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val householdDao: CachedHouseholdDao,
    private val memberDao: CachedHouseholdMemberDao,
    private val guard: CacheSessionGuard
) : HouseholdRepository {

    override suspend fun list(cursor: String?, limit: Int): Result<List<Household>> {
        val epoch = guard.epoch()
        val result = apiClient.listHouseholds(cursor = cursor, limit = limit)
        val page = result.getOrNull()
        if (page != null) {
            guard.writeIfCurrent(epoch) {
                householdDao.upsertAll(page.households.map { it.toCached() })
            }
        }
        return result.map { page -> page.households }
    }

    override suspend fun getWithMembers(id: String): Result<HouseholdDetail> {
        val epoch = guard.epoch()
        val result = apiClient.getHousehold(id)
        val detail = result.getOrNull()
        val household = detail?.household
        if (household != null) {
            val members = detail.members.orEmpty()
            guard.writeIfCurrent(epoch) {
                householdDao.upsert(household.toCached())
                memberDao.deleteByHouseholdId(id)
                memberDao.upsertAll(members.map { it.toCached() })
            }
            return Result.success(HouseholdDetail(household = household, members = members))
        }
        return result.map { d ->
            HouseholdDetail(household = d.household ?: Household(), members = d.members.orEmpty())
        }
    }

    override suspend fun create(name: String, type: String, address: Address?): Result<Household> {
        val epoch = guard.epoch()
        val result = apiClient.createHousehold(
            HouseholdInput(name = name, type = type, address = address)
        )
        result.getOrNull()?.let { guard.writeIfCurrent(epoch) { householdDao.upsert(it.toCached()) } }
        return result
    }

    override suspend fun update(
        id: String,
        name: String,
        type: String,
        address: Address?
    ): Result<Household> {
        val epoch = guard.epoch()
        val input = HouseholdInput(
            name = name,
            type = type,
            address = address,
            clearAddress = address == null
        )
        val result = apiClient.updateHousehold(id, input)
        result.getOrNull()?.let { guard.writeIfCurrent(epoch) { householdDao.upsert(it.toCached()) } }
        return result
    }

    override suspend fun listForMember(vcardUid: String): Result<List<MemberHousehold>> =
        apiClient.listHouseholds(
            cursor = null,
            limit = MEMBER_HOUSEHOLDS_LIMIT,
            includeMembers = true,
            memberVcardUid = vcardUid
        ).map { page ->
            val byHousehold = page.members.orEmpty().groupBy { it.householdId }
            page.households.map { MemberHousehold(it, byHousehold[it.id].orEmpty()) }
        }

    override suspend fun delete(id: String): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.deleteHousehold(id)
        if (result.isSuccess) {
            guard.writeIfCurrent(epoch) {
                householdDao.deleteById(id)
                memberDao.deleteByHouseholdId(id)
            }
        }
        return result
    }

    override suspend fun addMember(
        id: String,
        vcardUid: String,
        role: String?
    ): Result<HouseholdMember> {
        val epoch = guard.epoch()
        val result = apiClient.addHouseholdMember(
            id,
            // role must never serialize as null: the backend's member DTOs bind
            // `role` into a Go `string`, which rejects an explicit JSON null
            // with a 400. "" means "no role" (and the backend's `omitempty`
            // drops it entirely on add).
            HouseholdMemberInput(memberVCardUid = vcardUid, role = role.orEmpty())
        )
        result.getOrNull()?.let {
            guard.writeIfCurrent(epoch) { memberDao.upsertAll(listOf(it.toCached())) }
        }
        return result
    }

    override suspend fun removeMember(id: String, vcardUid: String): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.removeHouseholdMember(id, vcardUid)
        if (result.isSuccess) {
            guard.writeIfCurrent(epoch) { memberDao.deleteMember(id, vcardUid) }
        }
        return result
    }

    override suspend fun updateMember(id: String, vcardUid: String, role: String?): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.updateHouseholdMember(
            id,
            vcardUid,
            // Same null-role rule as addMember: the backend's PATCH binds role
            // into a plain Go string, so an explicit JSON null is a 400. ""
            // clears the role (matches web's `role: ''`).
            HouseholdMemberInput(memberVCardUid = vcardUid, role = role.orEmpty())
        )
        if (result.isSuccess) {
            // Re-pull the member rows so the cache reflects the new role.
            guard.writeIfCurrent(epoch) { memberDao.deleteByHouseholdId(id) }
            apiClient.getHousehold(id).getOrNull()?.members?.let { members ->
                guard.writeIfCurrent(epoch) {
                    memberDao.upsertAll(members.map { it.toCached() })
                }
            }
        }
        return result
    }

    override suspend fun suggestRelationships(id: String): Result<List<RelationshipEdge>> =
        apiClient.suggestHouseholdRelationships(id).map { it.suggestedEdges }

    override suspend fun applyAddress(
        householdId: String,
        mode: String,
        dryRun: Boolean,
        acknowledgeSensitive: Boolean,
        memberRevisions: Map<String, String>?
    ): Result<ApplyHouseholdAddressResponse> = apiClient.applyHouseholdAddress(
        householdId,
        ApplyHouseholdAddressInput(
            mode = mode,
            dryRun = dryRun,
            acknowledgeSensitive = acknowledgeSensitive,
            memberRevisions = memberRevisions
        )
    )

    override suspend fun suggestAddressHouseholds(): Result<List<AddressHouseholdSuggestion>> =
        apiClient.suggestAddressHouseholds().map { it.suggestions }

    override suspend fun acceptAddressSuggestion(
        input: AcceptHouseholdSuggestionInput
    ): Result<Household> {
        val epoch = guard.epoch()
        return apiClient.acceptHouseholdSuggestion(input).map { household ->
            guard.writeIfCurrent(epoch) { householdDao.upsert(household.toCached()) }
            household
        }
    }

    override suspend fun dismissAddressSuggestion(
        input: DismissHouseholdSuggestionInput
    ): Result<Unit> = apiClient.dismissHouseholdSuggestion(input)

    private fun Household.toCached(): CachedHousehold = CachedHousehold(
        id = id,
        name = name,
        type = type,
        updatedAt = updatedAt
    )

    private fun HouseholdMember.toCached(): CachedHouseholdMember = CachedHouseholdMember(
        id = id,
        householdId = householdId,
        memberVCardUid = memberVCardUid,
        role = role,
        since = since,
        until = until
    )

    private companion object {
        /** A contact is in a handful of households at most; one page covers it. */
        const val MEMBER_HOUSEHOLDS_LIMIT = 100
    }
}
