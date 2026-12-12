package com.mycorrhizal.crm.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #3454: [MIGRATION_20_21] adds `attempts` and `failedPermanently` to `pending_interactions`
 * so a poison row can be told apart from one that has simply not synced yet. Hand-written for the
 * same reason as every migration since 13: the destructive fallback would wipe the outbox, so the
 * "before" database carries unsynced rows through the hop.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Migration20To21Test {

    private lateinit var context: Context
    private lateinit var dbFile: java.io.File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        dbFile = context.getDatabasePath("migration-20-21-test.db")
        dbFile.delete()
    }

    @After
    fun teardown() {
        dbFile.delete()
    }

    private fun createV20Database() {
        val db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        LocalDatabaseSchemaFixtures.createV20Tables(db)
        db.execSQL(
            "INSERT INTO pending_interactions (timestampMillis, kind, phoneNumber, synced, " +
                "idempotencyKey) VALUES (1000, 'call', '5551234', 0, 'k1'), " +
                "(2000, 'message', '5559999', 0, 'k2'), (3000, 'call', '5550000', 1, 'k3')"
        )
        db.version = 20
        db.close()
    }

    private fun migrate(): AppDatabase = Room
        .databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
        .addMigrations(*REGISTERED_MIGRATIONS.toTypedArray())
        .build()

    @Test
    fun `every existing outbox row survives with zero attempts and not failed`() = runBlocking {
        createV20Database()

        val db = migrate()

        val rows = db.pendingInteractionDao().getUnsynced()
        assertEquals(listOf("k1", "k2"), rows.map { it.idempotencyKey })
        assertEquals(listOf(0, 0), rows.map { it.attempts })
        assertEquals(listOf(false, false), rows.map { it.failedPermanently })
        assertEquals(listOf("5551234", "5559999"), rows.map { it.phoneNumber })
        db.close()
    }

    @Test
    fun `a migrated row accepts a permanent-failure mark and leaves the queue`() = runBlocking {
        createV20Database()

        val db = migrate()
        val dao = db.pendingInteractionDao()
        val first = dao.getUnsynced().first()
        dao.markFailedPermanently(first.id)

        assertEquals(listOf("k2"), dao.getUnsynced().map { it.idempotencyKey })
        assertEquals(1, dao.countFailedPermanently())
        assertFalse(dao.getUnsynced().any { it.id == first.id })
        db.close()
    }
}
