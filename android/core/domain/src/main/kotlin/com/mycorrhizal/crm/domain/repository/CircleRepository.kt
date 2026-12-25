package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.CircleMember
import com.mycorrhizal.crm.model.network.CircleTimelinePage

/**
 * Circle data access. Online-first: writes go to the server and the returned
 * records are mirrored into the local cache. Circles use UUID string PKs.
 */
interface CircleRepository {
    /** All circles, cursor-paginated. */
    suspend fun list(cursor: String? = null, limit: Int = 100): Result<List<Circle>>

    /**
     * Every circle, following the server's page cursors (issue #3899). Does not fall back to
     * the saved circles offline: a partial or stale list would be misleading for the birthday
     * filter, whose own value cannot be read offline either. Mirrors every page into the local
     * cache and replaces the mirror when the walk completes.
     */
    suspend fun listAll(): Result<List<Circle>>

    /**
     * The circles a given contact belongs to, derived from the memberships
     * (`GET /circles?include_members=true` filtered client-side by VCard UID).
     * The contact detail payload's `crm.circles` is the legacy flat projection;
     * CircleMember join rows are the authoritative source, so M24's inline
     * editor derives membership from them. Also refreshes the local
     * circle/member mirror wholesale. Empty [vcardUid] short-circuits to
     * success with no circles (no network call).
     */
    suspend fun circlesForContact(vcardUid: String): Result<List<Circle>>

    /** A circle with its members. */
    suspend fun getWithMembers(id: String): Result<CircleDetail>

    /** Create a circle; returns the created circle. */
    suspend fun create(name: String): Result<Circle>

    /** Rename a circle; returns the updated circle. */
    suspend fun rename(id: String, name: String): Result<Circle>

    /**
     * Update name, description and colour together (issue #1995). An empty [description] or
     * [color] clears it; [color] must be a `CircleColors` token or "". Returns the saved circle.
     */
    suspend fun update(id: String, name: String, description: String, color: String): Result<Circle>

    /** One page (25) of the merged timeline of the circle's live members (issue #1995/#2361). */
    suspend fun getTimeline(circleId: String, cursor: String?): Result<CircleTimelinePage>

    /** Delete a circle (hard delete). */
    suspend fun delete(id: String): Result<Unit>

    /** Add a member (by contact VCard UID) to a circle. */
    suspend fun addMember(circleId: String, vcardUid: String): Result<CircleMember>

    /** Remove a member from a circle (hard delete join row). */
    suspend fun removeMember(circleId: String, vcardUid: String): Result<Unit>
}

data class CircleDetail(val circle: Circle, val members: List<CircleMember>)
