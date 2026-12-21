package com.mycorrhizal.crm.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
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

/**
 * Issue #3870: [MIGRATION_22_23] adds `cached_link_field_types`, a new table only — no existing
 * table's schema changes. Hand-written for the same reason as every migration since 13: the
 * destructive fallback would wipe the not-yet-synced outbox, so the "before" database carries
 * existing rows through the hop.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Migration22To23Test {

    private lateinit var context: Context
    private lateinit var dbFile: java.io.File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        dbFile = context.getDatabasePath("migration-22-23-test.db")
        dbFile.delete()
    }

    @After
    fun teardown() {
        dbFile.delete()
    }

    private fun createV22Database() {
        val db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        LocalDatabaseSchemaFixtures.createV22Tables(db)
        db.execSQL(
            "INSERT INTO pending_interactions (timestampMillis, kind, phoneNumber, synced, " +
                "idempotencyKey, attempts, failedPermanently) VALUES " +
                "(1000, 'call', '5551234', 0, 'k1', 2, 0)"
        )
        db.execSQL(
            "INSERT INTO cached_cadence_policies (id, entityId, targetIntervalDays, " +
                "qualifyingTypes, updatedAt, deleted) VALUES ('p1', 'e1', 30, '[]', NULL, 0)"
        )
        db.version = 22
        db.close()
    }

    private fun migrate(): AppDatabase = Room
        .databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
        .addMigrations(*REGISTERED_MIGRATIONS.toTypedArray())
        .build()

    @Test
    fun `existing rows survive and the link field types cache is usable`() = runBlocking {
        createV22Database()

        val db = migrate()

        val pending = db.pendingInteractionDao().getUnsynced()
        assertEquals(1, pending.size)
        assertEquals("5551234", pending[0].phoneNumber)
        assertEquals("k1", pending[0].idempotencyKey)
        assertEquals(2, pending[0].attempts)
        val policies = db.cachedCadencePolicyDao().getForContact("e1")
        assertEquals(1, policies.size)
        assertEquals(30, policies[0].targetIntervalDays)

        val dao = db.cachedLinkFieldTypeDao()
        assertTrue(dao.getAll().isEmpty())
        dao.upsertAll(
            listOf(
                CachedLinkFieldType(
                    id = "lft-1",
                    name = "WhatsApp",
                    protocol = "https://wa.me/{value}",
                    category = "messaging",
                    icon = "mdiWhatsapp",
                    isDefault = true,
                    position = 2
                ),
                CachedLinkFieldType(
                    id = "lft-2",
                    name = "Discord",
                    protocol = "",
                    category = "messaging",
                    icon = null,
                    isDefault = false,
                    position = 0
                )
            )
        )

        val stored = dao.getAll()
        assertEquals(listOf("lft-2", "lft-1"), stored.map { it.id })
        assertEquals("Discord", stored[0].name)
        assertEquals("", stored[0].protocol)
        assertEquals("messaging", stored[0].category)
        assertNull(stored[0].icon)
        assertEquals(false, stored[0].isDefault)
        assertEquals(0, stored[0].position)
        assertEquals("WhatsApp", stored[1].name)
        assertEquals("https://wa.me/{value}", stored[1].protocol)
        assertEquals("mdiWhatsapp", stored[1].icon)
        assertEquals(true, stored[1].isDefault)
        assertEquals(2, stored[1].position)

        dao.upsert(
            CachedLinkFieldType(
                id = "lft-2",
                name = "Discord",
                protocol = "https://discord.com/{value}",
                category = "messaging",
                icon = "mdiChatOutline",
                isDefault = false,
                position = 1
            )
        )
        assertEquals(2, dao.getAll().size)
        assertEquals("https://discord.com/{value}", dao.getAll().first().protocol)
        assertEquals("mdiChatOutline", dao.getAll().first().icon)

        dao.deleteById("lft-1")
        assertEquals(listOf("lft-2"), dao.getAll().map { it.id })
        db.close()
    }
}
