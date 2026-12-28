package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.domain.repository.MatchResult
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.network.ApiClient
import java.text.Normalizer
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import javax.inject.Inject

/**
 * ADR 0052: looks for an entry like a queued item, in the first page only. It asks the server,
 * never the saved copy. A match proves nothing about where the entry came from, so the caller
 * only reports it.
 */
class QueueMatchFinder @Inject constructor(private val apiClient: ApiClient) {

    suspend fun find(item: UnsentItem): MatchResult {
        val found = when (item.kind) {
            UnsentKind.NOTE -> item.note?.let { findNote(item, it) }
            UnsentKind.ACTIVITY -> item.activity?.let { findActivity(it) }
        }
        return when (found) {
            true -> MatchResult.MATCH
            false -> MatchResult.NONE
            null -> MatchResult.UNKNOWN
        }
    }

    /** Null when the server could not be asked. */
    private suspend fun findNote(item: UnsentItem, input: NoteInput): Boolean? {
        val contactId = item.contacts.firstOrNull()?.id ?: input.contactId
        val day = day(input.date)
        val notes = if (contactId == null) {
            apiClient.listNotes(limit = PAGE, scope = "unfiled").map { it.notes }
        } else {
            apiClient.listContactNotes(contactId, limit = PAGE, fromDate = day, toDate = day)
                .map { it.notes }
        }
        return notes.getOrNull()?.any { matches(it, input, contactId) }
    }

    private suspend fun findActivity(input: ActivityInput): Boolean? {
        val participant = input.contactIds?.firstOrNull()
        val day = day(input.date)
        val activities = if (participant == null) {
            apiClient.listActivities(limit = PAGE, includeContacts = true, search = input.title)
                .map { it.activities }
        } else {
            apiClient.listContactActivities(
                participant,
                limit = PAGE,
                fromDate = day,
                toDate = day
            ).map { it.activities }
        }
        return activities.getOrNull()?.any { matches(it, input) }
    }

    private fun matches(note: Note, input: NoteInput, contactId: Int?): Boolean =
        text(note.content) == text(input.content) &&
            day(note.date) == day(input.date) &&
            note.contactId == contactId

    private fun matches(activity: Activity, input: ActivityInput): Boolean =
        text(activity.title) == text(input.title) &&
            text(activity.type) == text(input.type) &&
            day(activity.date) == day(input.date) &&
            text(activity.description) == text(input.description) &&
            activity.contacts.orEmpty().map { it.id }.toSet() ==
            input.contactIds.orEmpty().toSet()

    private fun text(value: String?): String =
        Normalizer.normalize(value.orEmpty(), Normalizer.Form.NFC).trim()

    /** The calendar day, in UTC (ADR 0015). */
    private fun day(value: String?): String? = value?.let {
        try {
            OffsetDateTime.parse(it).withOffsetSameInstant(ZoneOffset.UTC).toLocalDate().toString()
        } catch (_: DateTimeParseException) {
            it.take(ISO_DAY)
        }
    }

    private companion object {
        const val PAGE = 100
        const val ISO_DAY = 10
    }
}
