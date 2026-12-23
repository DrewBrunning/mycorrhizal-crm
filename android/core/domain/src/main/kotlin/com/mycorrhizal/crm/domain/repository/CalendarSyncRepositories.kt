package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.CalendarSubscription
import com.mycorrhizal.crm.model.network.CalendarSubscriptionInput
import com.mycorrhizal.crm.model.network.CalendarSyncResult
import com.mycorrhizal.crm.model.network.ContactSubscription
import com.mycorrhizal.crm.model.network.ContactSubscriptionInput
import com.mycorrhizal.crm.model.network.ContactSyncResult

/**
 * Calendar (CalDAV/iCal) subscription CRUD + sync-now (issue #390's Android
 * follow-up, #628). Mirrors web's `frontend/src/api/calendars.ts` exactly;
 * every returned [CalendarSubscription] carries the full sync-health surface.
 */
interface CalendarSubscriptionRepository {
    suspend fun list(): Result<List<CalendarSubscription>>
    suspend fun create(input: CalendarSubscriptionInput): Result<CalendarSubscription>
    suspend fun update(id: Int, input: CalendarSubscriptionInput): Result<CalendarSubscription>
    suspend fun delete(id: Int): Result<Unit>
    suspend fun sync(id: Int): Result<CalendarSyncResult>
}

/**
 * Contact (CardDAV) subscriptions — list, add, edit, delete and sync-now (issue
 * #3901, web parity: `frontend/src/api/contactSubscriptions.ts`). Every returned
 * [ContactSubscription] carries the full sync-health surface, never the password.
 */
interface ContactSubscriptionRepository {
    suspend fun list(): Result<List<ContactSubscription>>
    suspend fun create(input: ContactSubscriptionInput): Result<ContactSubscription>
    suspend fun update(id: Int, input: ContactSubscriptionInput): Result<ContactSubscription>
    suspend fun delete(id: Int): Result<Unit>
    suspend fun sync(id: Int): Result<ContactSyncResult>
}
