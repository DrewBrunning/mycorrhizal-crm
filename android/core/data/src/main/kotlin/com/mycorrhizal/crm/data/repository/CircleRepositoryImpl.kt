package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CachedCircle
import com.mycorrhizal.crm.data.local.CachedCircleDao
import com.mycorrhizal.crm.data.local.CachedCircleMember
import com.mycorrhizal.crm.data.local.CachedCircleMemberDao
import com.mycorrhizal.crm.domain.repository.CircleDetail
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.CircleInput
import com.mycorrhizal.crm.model.network.CircleMember
import com.mycorrhizal.crm.model.network.CircleMemberInput
import com.mycorrhizal.crm.model.network.CircleTimelinePage
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.canServeSavedData
import com.mycorrhizal.crm.network.toApiErrorOrUnknown
import javax.inject.Inject

/**
 * Online-first circle access. Writes go to the server; successful responses
 * are mirrored into the Room cache. Membership join rows hard-delete (a join
 * row *is* its endpoints), so removal deletes the cached row outright. The circle list falls
 * back to the mirror when the server cannot be reached (issue #2629), flagged
 * `servedFromCache`.
 */
class CircleRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val circleDao: CachedCircleDao,
    private val memberDao: CachedCircleMemberDao,
    private val guard: CacheSessionGuard
) : CircleRepository {

    override suspend fun list(cursor: String?, limit: Int): Result<List<Circle>> {
        val epoch = guard.epoch()
        val result = apiClient.listCircles(cursor = cursor, limit = limit)
        val page = result.getOrNull()
        if (page != null) {
            guard.writeIfCurrent(epoch) {
                circleDao.upsertAll(page.circles.map { it.toCached() })
                // A complete first page is the whole set: drop the rows it does not contain so a
                // circle deleted elsewhere is not served from the mirror later. A partial page
                // only adds to it. Upsert first, prune second: a failure part-way never leaves
                // the mirror emptier than it was.
                if (cursor == null && page.nextCursor.isNullOrEmpty()) {
                    circleDao.deleteAllExcept(page.circles.map { it.id })
                }
            }
            return Result.success(page.circles)
        }
        val error = result.exceptionOrNull().toApiErrorOrUnknown()
        // Issue #2629: serve the saved copy (flagged, so the screen says so) when the server
        // cannot be reached. Only the first page: a saved first page is not a later page.
        if (cursor == null && error.canServeSavedData()) {
            val saved = guard.writeIfCurrent(epoch) { circleDao.getAll().map { it.toCircle() } }
            if (!saved.isNullOrEmpty()) return Result.success(saved)
        }
        return Result.failure(error)
    }

    override suspend fun listAll(): Result<List<Circle>> {
        val epoch = guard.epoch()
        val all = mutableListOf<Circle>()
        val seenCursors = mutableSetOf<String>()
        var cursor: String? = null
        while (true) {
            val page = apiClient.listCircles(
                cursor = cursor,
                limit = ALL_CIRCLES_PAGE_SIZE,
                includeMembers = false
            ).getOrElse { failure ->
                return Result.failure(failure)
            }
            guard.writeIfCurrent(epoch) {
                circleDao.upsertAll(page.circles.map { it.toCached() })
            }
            all += page.circles
            // ListCircles marks the last page with an empty next_cursor, and some callers omit
            // it; either ends the walk.
            val next = page.nextCursor?.takeIf { it.isNotEmpty() } ?: break
            if (!seenCursors.add(next)) {
                return Result.failure(ApiError.Parse("Repeated circle page cursor"))
            }
            cursor = next
        }
        // The walk returned the whole set: drop rows it does not contain, as a complete first
        // page does in list().
        guard.writeIfCurrent(epoch) { circleDao.deleteAllExcept(all.map { it.id }) }
        return Result.success(all)
    }

    override suspend fun circlesForContact(vcardUid: String): Result<List<Circle>> {
        val epoch = guard.epoch()
        if (vcardUid.isBlank()) return Result.success(emptyList())
        // One page rather than walking the cursor: the inline editor needs the circle set to
        // render its add menu, and members must be attached for the derivation. 100 is the
        // backend's maxLimit (GetCursorParams clamps anything higher), matching web's own
        // listCircles default — a user with >100 circles is a documented truncation.
        val result = apiClient.listCircles(includeMembers = true, limit = 100)
        if (result.isFailure) return result.map { it.circles }
        val page = result.getOrThrow()
        guard.writeIfCurrent(epoch) {
            circleDao.upsertAll(page.circles.map { it.toCached() })
            // Full snapshot — replace the member mirror wholesale rather than merging, so a
            // removed membership doesn't linger in the cache (join rows hard-delete server-side).
            memberDao.deleteAll()
            memberDao.upsertAll(page.members.orEmpty().map { it.toCached() })
        }
        val circleIds = page.members.orEmpty()
            .filter { it.memberVCardUid == vcardUid }
            .map { it.circleId }
            .toSet()
        return Result.success(page.circles.filter { it.id in circleIds })
    }

    override suspend fun getWithMembers(id: String): Result<CircleDetail> {
        val epoch = guard.epoch()
        val result = apiClient.getCircle(id)
        val detail = result.getOrNull()
        val circle = detail?.circle
        if (circle != null) {
            val members = detail.members.orEmpty()
            guard.writeIfCurrent(epoch) {
                circleDao.upsert(circle.toCached())
                memberDao.deleteByCircleId(id)
                memberDao.upsertAll(members.map { it.toCached() })
            }
            return Result.success(CircleDetail(circle = circle, members = members))
        }
        return result.map { d ->
            CircleDetail(
                circle = d.circle ?: Circle(),
                members = d.members.orEmpty()
            )
        }
    }

    override suspend fun create(name: String): Result<Circle> {
        val epoch = guard.epoch()
        val result = apiClient.createCircle(CircleInput(name = name))
        result.getOrNull()?.let { guard.writeIfCurrent(epoch) { circleDao.upsert(it.toCached()) } }
        return result
    }

    override suspend fun rename(id: String, name: String): Result<Circle> {
        val epoch = guard.epoch()
        val result = apiClient.updateCircle(id, CircleInput(name = name))
        result.getOrNull()?.let { guard.writeIfCurrent(epoch) { circleDao.upsert(it.toCached()) } }
        return result
    }

    override suspend fun update(
        id: String,
        name: String,
        description: String,
        color: String
    ): Result<Circle> {
        val epoch = guard.epoch()
        val result = apiClient.updateCircle(
            id,
            CircleInput(name = name, description = description, color = color)
        )
        result.getOrNull()?.let { guard.writeIfCurrent(epoch) { circleDao.upsert(it.toCached()) } }
        return result
    }

    override suspend fun getTimeline(
        circleId: String,
        cursor: String?
    ): Result<CircleTimelinePage> =
        apiClient.getCircleTimeline(circleId, cursor = cursor, limit = TIMELINE_PAGE_SIZE)

    override suspend fun delete(id: String): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.deleteCircle(id)
        if (result.isSuccess) {
            guard.writeIfCurrent(epoch) {
                circleDao.deleteById(id)
                memberDao.deleteByCircleId(id)
            }
        }
        return result
    }

    override suspend fun addMember(circleId: String, vcardUid: String): Result<CircleMember> {
        val epoch = guard.epoch()
        val result = apiClient.addCircleMember(
            circleId,
            CircleMemberInput(memberVCardUid = vcardUid)
        )
        result.getOrNull()?.let {
            guard.writeIfCurrent(epoch) { memberDao.upsertAll(listOf(it.toCached())) }
        }
        return result
    }

    override suspend fun removeMember(circleId: String, vcardUid: String): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.removeCircleMember(circleId, vcardUid)
        if (result.isSuccess) {
            guard.writeIfCurrent(epoch) { memberDao.deleteMember(circleId, vcardUid) }
        }
        return result
    }

    private fun Circle.toCached(): CachedCircle = CachedCircle(
        id = id,
        name = name,
        updatedAt = updatedAt,
        description = description,
        color = color
    )

    private fun CachedCircle.toCircle(): Circle = Circle(
        id = id,
        name = name,
        updatedAt = updatedAt,
        description = description,
        color = color,
        servedFromCache = true
    )

    private fun CircleMember.toCached(): CachedCircleMember = CachedCircleMember(
        id = id,
        circleId = circleId,
        memberVCardUid = memberVCardUid
    )

    private companion object {
        const val TIMELINE_PAGE_SIZE = 25
        const val ALL_CIRCLES_PAGE_SIZE = 100
    }
}
