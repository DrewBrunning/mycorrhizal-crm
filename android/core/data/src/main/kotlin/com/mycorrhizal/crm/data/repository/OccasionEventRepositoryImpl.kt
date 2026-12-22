package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.compat.DefaultServerCapabilitiesStore
import com.mycorrhizal.crm.data.local.CacheSurfaces
import com.mycorrhizal.crm.data.local.CacheSyncState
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
import com.mycorrhizal.crm.network.canServeSavedData
import com.mycorrhizal.crm.network.toApiErrorOrUnknown
import java.time.Clock
import java.time.Instant
import javax.inject.Inject

/**
 * Online-first occasion-event access (docs/adrs/0026-occasions-events.md, issue
 * #1228; ADR 0048 offline reads). Listing replaces the cached events and (when
 * the server supports `?include=attendees`) their attendees in one transaction.
 * A connectivity-class failure serves the saved list/detail with
 * `servedFromCache`; 404/403/validation errors never fall back.
 */
class OccasionEventRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val dao: CachedOccasionEventDao,
    private val capabilitiesStore: ServerCapabilitiesStore,
    private val clock: Clock
) : OccasionEventRepository {

    /** Test/simple construction: fail-open capabilities and the system clock. */
    constructor(apiClient: ApiClient, dao: CachedOccasionEventDao) : this(
        apiClient,
        dao,
        DefaultServerCapabilitiesStore(),
        Clock.systemUTC()
    )

    private fun attendeesSupported(): Boolean = ServerCapabilities.isSupported(
        capabilitiesStore.current().serverVersion,
        ServerFeature.OCCASION_EVENT_LIST_ATTENDEES
    )

    override suspend fun list(): Result<List<OccasionEvent>> {
        val includesAttendees = attendeesSupported()
        val result = apiClient.listOccasionEvents(includeAttendees = includesAttendees)
        val page = result.getOrNull()
        if (page != null) {
            val live = page.occasionEvents.filterNot { it.deleted }
            val events = live.map { it.toCached() }
            val attendees = if (includesAttendees) {
                live.flatMap { event ->
                    event.attendees.map { it.toCached(event.id) }
                }
            } else {
                emptyList()
            }
            dao.replaceAll(events, attendees)
            recordSuccess(attendeesSupported = includesAttendees)
            return Result.success(page.occasionEvents)
        }
        val error = result.exceptionOrNull().toApiErrorOrUnknown()
        if (error.canServeSavedData()) {
            val saved = dao.getAll()
            if (saved.isNotEmpty()) {
                val sync = recordAttempt("cached")
                val supported = sync?.attendeesSupported ?: includesAttendees
                val events = saved.map { cached ->
                    cached.toEvent(
                        servedFromCache = true,
                        lastSyncedAt = sync?.lastSyncedAt,
                        attendees = if (supported) {
                            dao.getAttendeesForEvent(cached.id).map { it.toView() }
                        } else {
                            emptyList()
                        }
                    )
                }
                return Result.success(events)
            }
        }
        recordAttempt("error")
        return Result.failure(error)
    }

    override suspend fun get(id: String): Result<OccasionEventDetail> {
        val result = apiClient.getOccasionEvent(id)
        val detail = result.getOrNull()
        if (detail != null) {
            val event = detail.occasionEvent
            if (event != null) {
                val supported = attendeesSupported()
                val attendees = if (supported) {
                    detail.attendees.map { it.toCached(id) }
                } else {
                    emptyList()
                }
                dao.replaceEventWithAttendees(event.toCached(), attendees)
                recordSuccess(attendeesSupported = supported)
            }
            return Result.success(detail)
        }
        val error = result.exceptionOrNull().toApiErrorOrUnknown()
        if (error.canServeSavedData()) {
            val saved = dao.getById(id)
            if (saved != null && !saved.deleted) {
                val sync = recordAttempt("cached")
                // Only a completed list/detail sync that carried attendees can back an offline roster.
                val supported = sync?.attendeesSupported == true
                val attendees = if (supported) {
                    dao.getAttendeesForEvent(id).map { it.toView() }
                } else {
                    emptyList()
                }
                return Result.success(
                    OccasionEventDetail(
                        occasionEvent = saved.toEvent(
                            servedFromCache = true,
                            lastSyncedAt = sync?.lastSyncedAt,
                            attendees = attendees
                        ),
                        attendees = attendees,
                        servedFromCache = true,
                        lastSyncedAt = sync?.lastSyncedAt,
                        attendeesUnavailableOffline = !supported
                    )
                )
            }
        }
        recordAttempt("error")
        return Result.failure(error)
    }

    override suspend fun create(input: OccasionEventInput): Result<OccasionEvent> {
        val result = apiClient.createOccasionEvent(input)
        result.getOrNull()?.let { dao.upsert(it.toCached()) }
        return result
    }

    override suspend fun update(id: String, input: OccasionEventInput): Result<OccasionEvent> {
        val result = apiClient.updateOccasionEvent(id, input)
        result.getOrNull()?.let { dao.upsert(it.toCached()) }
        return result
    }

    override suspend fun delete(id: String): Result<Unit> {
        val result = apiClient.deleteOccasionEvent(id)
        if (result.isSuccess) dao.deleteById(id)
        return result
    }

    override suspend fun addAttendee(
        eventId: String,
        input: OccasionEventAttendeeInput
    ): Result<OccasionEventAttendee> = apiClient.addOccasionEventAttendee(eventId, input)

    override suspend fun updateAttendee(
        eventId: String,
        vcardUid: String,
        rsvp: String
    ): Result<OccasionEventAttendee> = apiClient.updateOccasionEventAttendee(
        eventId,
        vcardUid,
        rsvp
    )

    override suspend fun removeAttendee(eventId: String, vcardUid: String): Result<Unit> =
        apiClient.removeOccasionEventAttendee(eventId, vcardUid)

    override suspend fun suggestInvitees(
        circleIds: List<String>,
        eventId: String?
    ): Result<List<InviteeSuggestion>> =
        apiClient.suggestInvitees(circleIds, eventId).map { it.suggestions }

    private suspend fun recordSuccess(attendeesSupported: Boolean) {
        val now = Instant.now(clock).toString()
        val existing = dao.getSyncState(CacheSurfaces.OCCASION_EVENTS)
        dao.upsertSyncState(
            (existing ?: CacheSyncState(surface = CacheSurfaces.OCCASION_EVENTS)).copy(
                lastSyncedAt = now,
                lastAttemptAt = now,
                lastResult = "success",
                rowCount = dao.count(),
                approxBytes = dao.approxBytes(),
                attendeesSupported = attendeesSupported
            )
        )
    }

    private suspend fun recordAttempt(result: String): CacheSyncState? {
        val existing = dao.getSyncState(CacheSurfaces.OCCASION_EVENTS)
        val updated = (existing ?: CacheSyncState(surface = CacheSurfaces.OCCASION_EVENTS)).copy(
            lastAttemptAt = Instant.now(clock).toString(),
            lastResult = result,
            rowCount = dao.count(),
            approxBytes = dao.approxBytes()
        )
        dao.upsertSyncState(updated)
        return existing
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
        attendees: List<OccasionEventAttendeeView>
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
