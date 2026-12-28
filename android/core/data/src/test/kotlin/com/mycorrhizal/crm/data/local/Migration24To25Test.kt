package com.mycorrhizal.crm.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.repository.PendingInteractionRepositoryImpl
import com.mycorrhizal.crm.domain.repository.HeldRows
import kotlinx.coroutines.runBlocking
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #4316: the outbox gains the server address kept rows were recorded for. Rows
 * kept by an older app version have none, so they are held as "address unknown" and
 * every row, live, kept or parked, survives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Migration24To25Test {

    private lateinit var context: Context
    private lateinit var dbFile: java.io.File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        dbFile = context.getDatabasePath("migration-24-25-test.db")
        dbFile.delete()
        val db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        LocalDatabaseSchemaFixtures.createV24Tables(db)
        db.execSQL(
            "INSERT INTO pending_interactions (id, timestampMillis, kind, phoneNumber, synced, " +
                "idempotencyKey, ownerKey, attempts, failedPermanently) VALUES " +
                "(1, 1000, 'call', '5551234', 0, 'k1', NULL, 2, 0), " +
                "(2, 2000, 'message', '5559999', 0, 'k2', 'p1:7', 0, 0), " +
                "(3, 3000, 'call', '5550000', 0, 'k3', 'p1:7', 20, 1)"
        )
        db.version = 24
        db.close()
    }

    @After
    fun teardown() {
        dbFile.delete()
    }

    @Test
    fun `every row survives and older kept rows have an unknown address`() = runBlocking {
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .addMigrations(*REGISTERED_MIGRATIONS.toTypedArray())
            .build()
        val repository = PendingInteractionRepositoryImpl(
                db.pendingInteractionDao(),
                db,
                mockk(),
                { mockk() }
            )

        assertEquals(
            listOf("k1", "k2", "k3"),
            db.pendingInteractionDao().getAllUnsynced().map { it.idempotencyKey }
        )
        assertEquals("live rows stay live", listOf(1L), repository.unsynced().map { it.id })

        repository.adoptOwner("p1:7", "https://crm.example")
        assertEquals("never sent unasked", listOf(1L), repository.unsynced().map { it.id })
        assertEquals(HeldRows(null, 2), repository.held("p1:7"))

        repository.releaseHeld("p1:7", null)
        assertEquals(listOf(1L, 2L), repository.unsynced().map { it.id })
        db.close()
    }
}
