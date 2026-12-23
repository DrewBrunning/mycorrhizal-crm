package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.AcceptHouseholdSuggestionInput
import com.mycorrhizal.crm.model.network.Address
import com.mycorrhizal.crm.model.network.AddressHouseholdSuggestion
import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressResponse
import com.mycorrhizal.crm.model.network.DismissHouseholdSuggestionInput
import com.mycorrhizal.crm.model.network.Household
import com.mycorrhizal.crm.model.network.HouseholdApplyModes
import com.mycorrhizal.crm.model.network.HouseholdMember
import com.mycorrhizal.crm.model.network.RelationshipEdge

/**
 * Household data access. Online-first: writes go to the server and the
 * returned records are mirrored into the local cache. Households use UUID
 * string PKs and carry a type (family_unit|roommates|other).
 */
interface HouseholdRepository {
    /** All households, cursor-paginated. */
    suspend fun list(cursor: String? = null, limit: Int = 100): Result<List<Household>>

    /** A household with its members. */
    suspend fun getWithMembers(id: String): Result<HouseholdDetail>

    /** Create a household (optionally with a shared [address]); returns the created household. */
    suspend fun create(name: String, type: String, address: Address? = null): Result<Household>

    /**
     * Update a household; returns the updated household. The address is always stated (#3163:
     * the server keeps it only when the key is absent): [address] replaces it, null clears it.
     */
    suspend fun update(id: String, name: String, type: String, address: Address?): Result<Household>

    /** The caller's households that contain [vcardUid], each with its member rows. */
    suspend fun listForMember(vcardUid: String): Result<List<MemberHousehold>>

    /** Delete a household (hard delete). */
    suspend fun delete(id: String): Result<Unit>

    /** Add a member (by contact VCard UID) to a household. */
    suspend fun addMember(
        id: String,
        vcardUid: String,
        role: String? = null
    ): Result<HouseholdMember>

    /** Remove a member from a household (hard delete join row). */
    suspend fun removeMember(id: String, vcardUid: String): Result<Unit>

    /** Update a member's role/since/until. */
    suspend fun updateMember(id: String, vcardUid: String, role: String? = null): Result<Unit>

    /** Trigger the relationship-suggestion engine for a household; returns the newly created suggested edges. */
    suspend fun suggestRelationships(id: String): Result<List<RelationshipEdge>>

    /**
     * ADR 0051 / #3851: preview (`dryRun=true`) or apply the household's stored
     * address to its current non-pet members. [mode] is `fill_empty` or
     * `replace_home`; [acknowledgeSensitive] only matters on a real call whose
     * preview reported an above-normal sensitivity source. [memberRevisions]
     * echoes the preview's revisions on the confirming call; a missing entry
     * makes that member `skipped_stale`.
     */
    suspend fun applyAddress(
        householdId: String,
        mode: String = HouseholdApplyModes.FILL_EMPTY,
        dryRun: Boolean = true,
        acknowledgeSensitive: Boolean = false,
        memberRevisions: Map<String, String>? = null
    ): Result<ApplyHouseholdAddressResponse>

    /** T40: scan the user's contacts for shared-address household suggestions (read-only). */
    suspend fun suggestAddressHouseholds(): Result<List<AddressHouseholdSuggestion>>

    /** T40: materialize a household from a suggested group; returns the created household. */
    suspend fun acceptAddressSuggestion(input: AcceptHouseholdSuggestionInput): Result<Household>

    /** T40: permanently dismiss a suggested group so the scan stops offering it. */
    suspend fun dismissAddressSuggestion(input: DismissHouseholdSuggestionInput): Result<Unit>
}

data class HouseholdDetail(val household: Household, val members: List<HouseholdMember>)

/** A household that contains a given contact, with all of its member rows. */
data class MemberHousehold(val household: Household, val members: List<HouseholdMember>)
