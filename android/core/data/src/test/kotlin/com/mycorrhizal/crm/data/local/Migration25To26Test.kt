package com.mycorrhizal.crm.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.repository.PendingInteractionRepositoryImpl
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #4330: the outbox records when a row was first sent. Existing rows keep both new
 * columns null, so they count as never sent and are sent once more.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Migration25To26Test {

    private lateinit var context: Context
    private lateinit var dbFile: java.io.File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        dbFile = context.getDatabasePath("migration-25-26-test.db")
        dbFile.delete()
        val db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        LocalDatabaseSchemaFixtures.createV25Tables(db)
        db.execSQL(
            "INSERT INTO pending_interactions (id, timestampMillis, kind, phoneNumber, synced, " +
                "idempotencyKey, ownerKey, attempts, failedPermanently, ownerServerUrl) VALUES " +
                "(1, 1000, 'call', '5551234', 0, 'k1', NULL, 2, 0, NULL), " +
                "(2, 2000, 'message', '5559999', 0, 'k2', 'p1:7', 0, 0, 'https://crm.example'), " +
                "(3, 3000, 'call', '5550000', 0, 'k3', NULL, 20, 1, NULL)"
        )
        db.version = 25
        db.close()
    }

    @After
    fun teardown() {
        dbFile.delete()
    }

    @Test
    fun `every row survives and counts as never sent`() = runBlocking {
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .addMigrations(*REGISTERED_MIGRATIONS.toTypedArray())
            .build()

        val rows = db.pendingInteractionDao().getAllUnsynced()

        assertEquals(listOf("k1", "k2", "k3"), rows.map { it.idempotencyKey })
        assertEquals(listOf(2, 0, 20), rows.map { it.attempts })
        rows.forEach {
            assertNull(it.firstSentAt)
            assertNull(it.keyWindowHours)
        }
        assertEquals("https://crm.example", rows[1].ownerServerUrl)
        db.close()
    }
}
