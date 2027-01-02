package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.compat.DefaultServerCapabilitiesStore
import com.mycorrhizal.crm.data.local.CacheScopes
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CacheSurfaces
import com.mycorrhizal.crm.data.local.CacheWriteOrder
import com.mycorrhizal.crm.data.local.CachedOccasionEvent
import com.mycorrhizal.crm.data.local.CachedOccasionEventAttendee
import com.mycorrhizal.crm.data.local.CachedOccasionEventDao
import com.mycorrhizal.crm.domain.compat.ServerCapabilities
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesStore
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.domain.repository.OccasionEventRepository
import com.mycorrhizal.crm.model.network.InviteeSuggestion
import com.mycorrhizal.crm.model.network.OccasionEvent
import com.mycorrhizal.crm.model.network.OccasionEventAttendee
import com.mycorrhizal.crm.model.network.OccasionEventAttendeeInput
import com.mycorrhizal.crm.model.network.OccasionEventAttendeeView
import com.mycorrhizal.crm.model.network.OccasionEventDetail
import com.mycorrhizal.crm.model.network.OccasionEventInput
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.canServeSavedData
import com.mycorrhizal.crm.network.toApiErrorOrUnknown
import java.time.Clock
import java.time.Instant
import javax.inject.Inject

/**
 * Online-first occasion-event access (docs/adrs/0026-occasions-events.md, issue
 * #1228; ADR 0048 offline reads). Listing walks every page, then mirrors the
 * events and each roster the server sent (`?include=attendees`, or an event
 * detail visit); events gone from a complete list are removed.
 * A connectivity-class failure serves the saved list/detail with
 * `servedFromCache`; 404/403/validation errors never fall back.
 */
class OccasionEventRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val dao: CachedOccasionEventDao,
    private val capabilitiesStore: ServerCapabilitiesStore,
    private val clock: Clock,
    private val guard: CacheSessionGuard
) : OccasionEventRepository {

    private val order = CacheWriteOrder<String>()

    /** Test/simple construction: fail-open capabilities and the system clock. */
    constructor(apiClient: ApiClient, dao: CachedOccasionEventDao) : this(
        apiClient,
        dao,
        DefaultServerCapabilitiesStore(),
        Clock.systemUTC(),
        CacheSessionGuard()
    )

    private fun attendeesSupported(): Boolean = ServerCapabilities.isSupported(
        capabilitiesStore.current().serverVersion,
        ServerFeature.OCCASION_EVENT_LIST_ATTENDEES
    )

    override suspend fun list(): Result<List<OccasionEvent>> {
        val epoch = guard.epoch()
        val ticket = order.ticket()
        val includesAttendees = attendeesSupported()
        val fetched = mutableListOf<OccasionEvent>()
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        var failure: Throwable? = null
        do {
            val result = apiClient.listOccasionEvents(
                includeAttendees = includesAttendees,
                cursor = cursor,
                limit = CRAWL_PAGE_SIZE
            )
            val page = result.getOrNull()
            if (page == null) {
                failure = result.exceptionOrNull().toApiErrorOrUnknown()
            } else {
                fetched += page.occasionEvents
                cursor = page.nextCursor?.takeIf { it.isNotEmpty() }
                if (cursor != null && !cursors.add(cursor)) {
                    failure = ApiError.Unknown(IllegalStateException("repeating page cursor"))
                }
            }
        } while (failure == null && cursor != null)

        val events = fetched.distinctBy { it.id }
        guard.writeIfCurrent(epoch) {
            if (!order.claimList(CacheScopes.ALL, ticket)) return@writeIfCurrent
            cacheList(events.filterNot { it.deleted }, failure == null, order.newerThan(ticket))
            if (failure == null) {
                dao.recordSuccess(
                    CacheSurfaces.OCCASION_EVENTS,
                    CacheScopes.ALL,
                    Instant.now(clock),
                    dao.count(),
                    dao.approxBytes()
                )
            }
        }
        if (failure == null) return Result.success(events)
        val error = failure.toApiErrorOrUnknown()
        if (error.canServeSavedData()) {
            val saved = guard.writeIfCurrent(epoch) { savedEvents() }
            if (!saved.isNullOrEmpty()) return Result.success(saved)
        }
        guard.writeIfCurrent(epoch) { recordAttempt("error") }
        return Result.failure(error)
    }

    private suspend fun savedEvents(): List<OccasionEvent> {
        val saved = dao.getAll()
        if (saved.isEmpty()) return emptyList()
        recordAttempt("cached")
        val lastSyncedAt = listSyncedAt()
        return saved.newestFirst().map { cached ->
            cached.toEvent(
                servedFromCache = true,
                lastSyncedAt = lastSyncedAt,
                attendees = rosterOf(cached)
            )
        }
    }

    private suspend fun cacheList(
        listed: List<OccasionEvent>,
        complete: Boolean,
        newer: Set<String>
    ) {
        val live = listed.filterNot { it.id in newer }
        if (live.isEmpty() && !complete) return
        // Keyed off the response, not the request: a server that ignores `include` sends no key.
        val rosters = live.mapNotNull { event ->
            event.attendees?.let { roster -> event.id to roster.map { it.toCached(event.id) } }
        }.toMap()
        dao.applyList(
            live.map { it.toCached() },
            rosters,
            Instant.now(clock).toString(),
            complete,
            newer
        )
    }

    override suspend fun get(id: String): Result<OccasionEventDetail> {
        val epoch = guard.epoch()
        val result = apiClient.getOccasionEvent(id)
        val detail = result.getOrNull()
        if (detail != null) {
            // The detail always carries the roster, whatever the server's list supports.
            detail.occasionEvent?.let { event ->
                guard.writeIfCurrent(epoch) {
                    order.wrote(id)
                    dao.replaceEventWithAttendees(
                        event.toCached(),
                        detail.attendees.map { it.toCached(id) },
                        Instant.now(clock).toString()
                    )
                }
            }
            return Result.success(detail)
        }
        val error = result.exceptionOrNull().toApiErrorOrUnknown()
        if (error.canServeSavedData()) {
            val saved = guard.writeIfCurrent(epoch) { savedDetail(id) }
            if (saved != null) return Result.success(saved)
        }
        guard.writeIfCurrent(epoch) { recordAttempt("error") }
        return Result.failure(error)
    }

    private suspend fun savedDetail(id: String): OccasionEventDetail? {
        val saved = dao.getById(id)?.takeUnless { it.deleted } ?: return null
        recordAttempt("cached")
        val roster = rosterOf(saved)
        // The roster is the oldest part shown; without one, only the list time applies.
        val lastSyncedAt = saved.rosterSyncedAt ?: listSyncedAt()
        return OccasionEventDetail(
            occasionEvent = saved.toEvent(
                servedFromCache = true,
                lastSyncedAt = lastSyncedAt,
                attendees = roster
            ),
            attendees = roster.orEmpty(),
            servedFromCache = true,
            lastSyncedAt = lastSyncedAt,
            attendeesUnavailableOffline = roster == null
        )
    }

    /** The saved roster, or null when it is unknown (as opposed to empty). */
    private suspend fun rosterOf(event: CachedOccasionEvent): List<OccasionEventAttendeeView>? =
        event.rosterSyncedAt?.let { dao.getAttendeesForEvent(event.id).map { it.toView() } }

    private suspend fun listSyncedAt(): String? =
        dao.lastSyncedAt(CacheSurfaces.OCCASION_EVENTS, CacheScopes.ALL)

    /** The server's list order: last update, then id, both descending. */
    private fun List<CachedOccasionEvent>.newestFirst(): List<CachedOccasionEvent> = sortedWith(
        compareByDescending<CachedOccasionEvent> { instantOrNull(it.updatedAt) ?: Instant.MIN }
            .thenByDescending { it.id }
    )

    override suspend fun create(input: OccasionEventInput): Result<OccasionEvent> {
        val epoch = guard.epoch()
        val result = apiClient.createOccasionEvent(input)
        result.getOrNull()?.let { mirror(it, epoch) }
        return result
    }

    override suspend fun update(id: String, input: OccasionEventInput): Result<OccasionEvent> {
        val epoch = guard.epoch()
        val result = apiClient.updateOccasionEvent(id, input)
        result.getOrNull()?.let { mirror(it, epoch) }
        return result
    }

    override suspend fun delete(id: String): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.deleteOccasionEvent(id)
        if (result.isSuccess) {
            guard.writeIfCurrent(epoch) {
                order.wrote(id)
                dao.deleteById(id)
            }
        }
        return result
    }

    // The screen refetches after an edit, but that refetch can fail; the mirror must not keep
    // showing the roster from before the edit.
    override suspend fun addAttendee(
        eventId: String,
        input: OccasionEventAttendeeInput
    ): Result<OccasionEventAttendee> {
        val epoch = guard.epoch()
        val result = apiClient.addOccasionEventAttendee(eventId, input)
        // The response has no contact name, so the row cannot be mirrored.
        if (result.isSuccess) {
            guard.writeIfCurrent(epoch) {
                order.wrote(eventId)
                dao.markRosterUnknown(eventId)
            }
        }
        return result
    }

    override suspend fun updateAttendee(
        eventId: String,
        vcardUid: String,
        rsvp: String
    ): Result<OccasionEventAttendee> {
        val epoch = guard.epoch()
        val result = apiClient.updateOccasionEventAttendee(eventId, vcardUid, rsvp)
        if (result.isSuccess) {
            guard.writeIfCurrent(epoch) {
                order.wrote(eventId)
                dao.updateRsvp(eventId, vcardUid, rsvp)
            }
        }
        return result
    }

    override suspend fun removeAttendee(eventId: String, vcardUid: String): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.removeOccasionEventAttendee(eventId, vcardUid)
        if (result.isSuccess) {
            guard.writeIfCurrent(epoch) {
                order.wrote(eventId)
                dao.deleteAttendee(eventId, vcardUid)
            }
        }
        return result
    }

    override suspend fun suggestInvitees(
        circleIds: List<String>,
        eventId: String?
    ): Result<List<InviteeSuggestion>> =
        apiClient.suggestInvitees(circleIds, eventId).map { it.suggestions }

    private suspend fun mirror(event: OccasionEvent, epoch: Long) {
        guard.writeIfCurrent(epoch) {
            order.wrote(event.id)
            dao.upsert(event.toCached())
        }
    }

    private suspend fun recordAttempt(result: String) {
        dao.recordAttempt(
            CacheSurfaces.OCCASION_EVENTS,
            CacheScopes.ALL,
            result,
            Instant.now(clock),
            dao.count(),
            dao.approxBytes()
        )
    }

    private fun OccasionEvent.toCached(): CachedOccasionEvent = CachedOccasionEvent(
        id = id,
        title = title,
        startsAt = startsAt,
        endsAt = endsAt,
        location = location,
        sensitivity = sensitivity,
        notes = notes,
        updatedAt = updatedAt ?: createdAt,
        deleted = deleted
    )

    private fun CachedOccasionEvent.toEvent(
        servedFromCache: Boolean,
        lastSyncedAt: String?,
        attendees: List<OccasionEventAttendeeView>?
    ): OccasionEvent = OccasionEvent(
        id = id,
        createdAt = updatedAt,
        updatedAt = updatedAt,
        title = title,
        startsAt = startsAt,
        endsAt = endsAt,
        location = location,
        sensitivity = sensitivity,
        notes = notes,
        deleted = deleted,
        attendees = attendees,
        servedFromCache = servedFromCache,
        lastSyncedAt = lastSyncedAt
    )

    private fun OccasionEventAttendeeView.toCached(eventId: String): CachedOccasionEventAttendee =
        CachedOccasionEventAttendee(
            id = id.ifBlank { "$eventId:$entityId" },
            eventId = eventId,
            entityId = entityId,
            contactId = contactId.takeIf { it != 0 },
            contactName = contactName,
            rsvp = rsvp
        )

    private fun CachedOccasionEventAttendee.toView(): OccasionEventAttendeeView =
        OccasionEventAttendeeView(
            id = id,
            eventId = eventId,
            entityId = entityId,
            contactId = contactId ?: 0,
            contactName = contactName,
            rsvp = rsvp
        )
}
