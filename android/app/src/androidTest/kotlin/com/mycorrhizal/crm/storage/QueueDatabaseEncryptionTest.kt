package com.mycorrhizal.crm.storage

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.RoomDatabaseRecovery
import com.mycorrhizal.crm.data.queue.PendingWrite
import com.mycorrhizal.crm.data.queue.PendingWriteState
import com.mycorrhizal.crm.data.queue.QueueAvailability
import com.mycorrhizal.crm.data.queue.QueueDatabase
import com.mycorrhizal.crm.data.queue.QueueDatabaseHolder
import com.mycorrhizal.crm.data.queue.QueueKind
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR 0052: the unsent-items database against real SQLCipher, whose native library does not load in
 * the Robolectric JVM. However the file is unreadable, it has to stay: it holds typed text that
 * exists nowhere else.
 */
@RunWith(AndroidJUnit4::class)
class QueueDatabaseEncryptionTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val passphrase = "0a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20212223242526272829"
    private val plantedText = "planted-unsent-note-text"

    private val names = mutableListOf<String>()
    private val opened = mutableListOf<QueueDatabase>()

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        names.forEach { context.deleteDatabase(it) }
    }

    private fun databaseFile(name: String): File {
        context.deleteDatabase(name)
        names += name
        return context.getDatabasePath(name)
    }

    private fun holder(file: File, key: String = passphrase) = QueueDatabaseHolder(
        dbFile = file,
        opener = { QueueDatabase.build(context, key, file.name).also { opened += it } },
        dispatcher = Dispatchers.IO
    )

    /** Writes one row and closes the database, so it is all in the main file. */
    private fun writeRow(file: File) = runBlocking {
        val db = QueueDatabase.build(context, passphrase, file.name)
        db.pendingWriteDao().insert(
            PendingWrite(
                localId = "w1",
                ownerKey = "p1:1",
                serverUrl = "https://crm.example.test",
                kind = QueueKind.NOTE,
                path = "/api/v1/notes",
                body = """{"content":"$plantedText"}""",
                contacts = "[]",
                entryDate = null,
                idempotencyKey = "key-1",
                createdAt = 1,
                state = PendingWriteState.PENDING
            )
        )
        db.close()
    }

    private suspend fun QueueDatabaseHolder.body(): String? =
        use { it.pendingWriteDao().getById("p1:1", "w1")?.body }

    @Test
    fun theFileIsNotReadableAsPlaintext() = runBlocking {
        val file = databaseFile("queue-encrypted-test.db")
        writeRow(file)

        // The database and any sidecar it left behind.
        val contents = file.parentFile!!.listFiles().orEmpty()
            .filter { it.name.startsWith(file.name) }
            .sortedBy { it.name.length }
            .joinToString("") { it.readBytes().toString(Charsets.ISO_8859_1) }

        assertFalse("plaintext SQLite header", contents.startsWith("SQLite format 3"))
        assertFalse("typed text on disk", plantedText in contents)
        assertEquals("""{"content":"$plantedText"}""", holder(file).body())
    }

    @Test
    fun aWrongKeyLeavesTheFileInPlace() = runBlocking {
        val file = databaseFile("queue-wrong-key-test.db")
        writeRow(file)
        val before = file.readBytes()
        val wrong = holder(file, key = "f".repeat(64))

        assertNull(wrong.body())

        assertEquals(QueueAvailability.UNAVAILABLE, wrong.availability.value)
        assertTrue("the file was deleted", file.exists())
        assertArrayEquals(before, file.readBytes())
        assertEquals("""{"content":"$plantedText"}""", holder(file).body())
    }

    /**
     * The case SQLCipher's default handler deletes the file in: `SQLITE_CORRUPT`, here from every
     * page after the first failing its authentication check. A wrong key is a different error.
     */
    @Test
    fun aCorruptFileIsKept() = runBlocking {
        val file = databaseFile("queue-corrupt-test.db")
        writeRow(file)
        val damaged = file.readBytes()
        assertTrue("expected more than one page", damaged.size > PAGE_SIZE)
        for (index in PAGE_SIZE until damaged.size) damaged[index] = 0x5a
        file.writeBytes(damaged)
        val holder = holder(file)

        assertNull(holder.body())

        assertEquals(QueueAvailability.UNAVAILABLE, holder.availability.value)
        assertTrue("the file was deleted", file.exists())
        assertArrayEquals(damaged, file.readBytes())
    }

    @Test
    fun deleteUnreadableReplacesAFileUnderAnotherKey() = runBlocking {
        val file = databaseFile("queue-delete-test.db")
        writeRow(file)
        val other = holder(file, key = "f".repeat(64))
        assertNull(other.body())

        other.deleteUnreadable()

        assertEquals(QueueAvailability.AVAILABLE, other.availability.value)
        assertEquals(0, other.use { it.pendingWriteDao().countByOwner("p1:1") })
    }

    @Test
    fun theRowSurvivesACacheRebuild() = runBlocking {
        val file = databaseFile("queue-survives-test.db")
        writeRow(file)
        val cacheFile = databaseFile("queue-survives-cache-test.db")
        cacheFile.parentFile!!.mkdirs()
        cacheFile.writeText("a cache that cannot be opened")

        RoomDatabaseRecovery.openOrRebuild(cacheFile) {
            Room.databaseBuilder(context, AppDatabase::class.java, cacheFile.name)
                .openHelperFactory(SupportOpenHelperFactory(passphrase.toByteArray()))
                .build()
        }.close()

        assertEquals("""{"content":"$plantedText"}""", holder(file).body())
    }

    private companion object {
        const val PAGE_SIZE = 4096
    }
}
