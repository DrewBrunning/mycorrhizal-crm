package com.mycorrhizal.crm.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #3453: [MIGRATION_20_21] adds the nullable `ownerKey` to `pending_interactions`. The
 * "before" database carries unsynced outbox rows, which must all survive as live (null owner)
 * rows, still visible to the sync path.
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
                "idempotencyKey) VALUES (1000, 'call', '5551234', 0, 'key-1'), " +
                "(2000, 'message', '5559999', 0, 'key-2'), (3000, 'call', '5550000', 1, 'key-3')"
        )
        db.version = 20
        db.close()
    }

    private fun migrate(): AppDatabase = Room
        .databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
        .addMigrations(*REGISTERED_MIGRATIONS.toTypedArray())
        .build()

    @Test
    fun `migration keeps every outbox row live with no owner and its idempotency key`() =
        runBlocking {
            createV20Database()

            val db = migrate()

            val live = db.pendingInteractionDao().getUnsynced()
            assertEquals(listOf("key-1", "key-2"), live.map { it.idempotencyKey })
            assertEquals(listOf(null, null), live.map { it.ownerKey })
            assertEquals(2, db.pendingInteractionDao().getAllUnsynced().size)
            db.close()
        }

    @Test
    fun `migrated rows can be tagged and hidden from the sync path`() = runBlocking {
        createV20Database()

        val db = migrate()
        db.pendingInteractionDao().assignOwner("p1:7", null)

        assertEquals(0, db.pendingInteractionDao().getUnsynced().size)
        assertEquals(2, db.pendingInteractionDao().getAllUnsynced().size)
        assertEquals(
            listOf("p1:7", "p1:7"),
            db.pendingInteractionDao().getAllUnsynced().map { it.ownerKey }
        )
        db.close()
    }
}
