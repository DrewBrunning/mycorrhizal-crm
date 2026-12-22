package com.mycorrhizal.crm.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ADR 0048 / issue #3361: [MIGRATION_23_24] completes the notes and gifts mirrors, adds the
 * occasion attendee child table and `cache_sync_state`, and preserves every existing row. The
 * pending outbox must survive too (why this is hand-written instead of destructive fallback).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Migration23To24Test {

    private lateinit var context: Context
    private lateinit var dbFile: java.io.File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        dbFile = context.getDatabasePath("migration-23-24-test.db")
        dbFile.delete()
    }

    @After
    fun teardown() {
        dbFile.delete()
    }

    private fun createV23Database() {
        val db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        LocalDatabaseSchemaFixtures.createV23Tables(db)
        db.execSQL(
            "INSERT INTO pending_interactions (timestampMillis, kind, phoneNumber, synced, " +
                "idempotencyKey, attempts, failedPermanently) VALUES " +
                "(1000, 'call', '5551234', 0, 'k1', 2, 0)"
        )
        db.execSQL(
            "INSERT INTO cached_notes (id, content, date, deleted) " +
                "VALUES (7, 'Loves climbing', '2026-12-01T00:00:00Z', 0)"
        )
        db.execSQL(
            "INSERT INTO cached_gifts (id, entityId, status, occasion, description, updatedAt, " +
                "deleted) VALUES ('g1', 'uid-1', 'idea', 'birthday', 'Socks', NULL, 0)"
        )
        db.execSQL(
            "INSERT INTO cached_occasion_events (id, title, startsAt, endsAt, location, " +
                "sensitivity, notes, updatedAt, deleted) VALUES " +
                "('e1', 'BBQ', '2026-07-04T15:00:00Z', NULL, 'Park', 'normal', NULL, NULL, 0)"
        )
        db.version = 23
        db.close()
    }

    private fun migrate(): AppDatabase = Room
        .databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
        .addMigrations(*REGISTERED_MIGRATIONS.toTypedArray())
        .build()

    @Test
    fun `existing rows survive and the completed mirrors are usable`() = runBlocking {
        createV23Database()

        val db = migrate()

        val pending = db.pendingInteractionDao().getUnsynced()
        assertEquals(1, pending.size)
        assertEquals("5551234", pending[0].phoneNumber)
        assertEquals("k1", pending[0].idempotencyKey)
        assertEquals(2, pending[0].attempts)

        val note = db.cachedNoteDao().getById(7)
        assertNotNull(note)
        assertEquals("Loves climbing", note!!.content)
        assertNull(note.uuid)
        assertNull(note.contactId)
        assertNull(note.revision)
        assertNull(note.updatedAt)

        val gift = db.cachedGiftDao().getForContact("uid-1").single()
        assertEquals("Socks", gift.description)
        assertNull(gift.url)
        assertNull(gift.notes)
        assertNull(gift.date)
        assertNull(gift.valueCents)
        assertNull(gift.currency)
        assertNull(gift.lifeEventId)
        assertNull(gift.activityId)

        assertEquals(1, db.cachedOccasionEventDao().getAll().size)
        assertTrue(db.cachedOccasionEventDao().getAllAttendees().isEmpty())

        // New attendee child table + sync state are fully usable.
        db.cachedOccasionEventDao().upsertAttendees(
            listOf(
                CachedOccasionEventAttendee(
                    id = "a1",
                    eventId = "e1",
                    entityId = "uid-1",
                    contactId = 3,
                    contactName = "Alice",
                    rsvp = "accepted"
                )
            )
        )
        assertEquals(1, db.cachedOccasionEventDao().getAttendeesForEvent("e1").size)
        db.cacheSyncStateDao().upsert(
            CacheSyncState(
                surface = CacheSurfaces.NOTES,
                lastSyncedAt = "2026-12-20T00:00:00Z",
                lastAttemptAt = "2026-12-20T00:00:00Z",
                lastResult = "success",
                rowCount = 1
            )
        )
        assertEquals(1, db.cacheSyncStateDao().get(CacheSurfaces.NOTES)?.rowCount)
        db.close()
    }

    @Test
    fun `deleting an event cascades its cached attendees`() = runBlocking {
        createV23Database()
        val db = migrate()

        db.cachedOccasionEventDao().upsertAttendees(
            listOf(CachedOccasionEventAttendee(id = "a1", eventId = "e1", entityId = "uid-1"))
        )
        db.cachedOccasionEventDao().deleteById("e1")

        assertTrue(db.cachedOccasionEventDao().getAllAttendees().isEmpty())
        db.close()
    }
}
