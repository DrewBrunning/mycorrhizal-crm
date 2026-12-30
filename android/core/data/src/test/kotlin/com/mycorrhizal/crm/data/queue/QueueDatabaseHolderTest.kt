package com.mycorrhizal.crm.data.queue

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QueueDatabaseHolderTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbFile: File = context.getDatabasePath("queue-holder-test.db")
    private val sidecars = listOf("-journal", "-wal", "-shm").map { File(dbFile.path + it) }
    private val opens = AtomicInteger()
    private var broken = false
    private val opened = mutableListOf<QueueDatabase>()

    private val holder = QueueDatabaseHolder(
        dbFile = dbFile,
        opener = {
            opens.incrementAndGet()
            if (broken) error("file is not a database")
            Room.databaseBuilder(context, QueueDatabase::class.java, dbFile.absolutePath)
                .build()
                .also { opened += it }
        },
        dispatcher = Dispatchers.IO
    )

    @Before
    fun setUp() {
        dbFile.parentFile?.mkdirs()
        (sidecars + dbFile).forEach { it.deleteRecursively() }
    }

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        (sidecars + dbFile).forEach { it.deleteRecursively() }
    }

    private fun writeUnreadableFile(): ByteArray {
        val bytes = "not a database".toByteArray()
        dbFile.writeBytes(bytes)
        sidecars.forEach { it.writeBytes(bytes) }
        return bytes
    }

    private suspend fun count(): Int? = holder.use { it.pendingWriteDao().countByOwner("p1:1") }

    private suspend fun insert() = holder.use { it.pendingWriteDao().insert(pendingWrite()) }

    @Test
    fun `the database is not opened until it is used`() = runBlocking {
        assertEquals(QueueAvailability.AVAILABLE, holder.availability.value)
        assertEquals(0, opens.get())

        insert()

        assertEquals(1, count())
        assertEquals(1, opens.get())
    }

    @Test
    fun `two concurrent first uses open the database once`() = runBlocking {
        List(2) { async(Dispatchers.Default) { count() } }.awaitAll()

        assertEquals(1, opens.get())
    }

    @Test
    fun `a failed open keeps the file and reports the queue unavailable`() = runBlocking {
        val bytes = writeUnreadableFile()
        broken = true
        var ran = false

        assertNull(holder.use { ran = true })

        assertFalse(ran)
        assertEquals(QueueAvailability.UNAVAILABLE, holder.availability.value)
        assertArrayEquals(bytes, dbFile.readBytes())
    }

    @Test
    fun `a failed migration keeps the file`() = runBlocking {
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { it.version = QUEUE_DB_VERSION + 1 }

        assertNull(holder.use { })

        assertEquals(QueueAvailability.UNAVAILABLE, holder.availability.value)
        SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY)
            .use { assertEquals(QUEUE_DB_VERSION + 1, it.version) }
    }

    @Test
    fun `a later use opens again and restores availability`() = runBlocking {
        broken = true
        assertNull(count())
        broken = false

        assertEquals(0, count())
        assertEquals(QueueAvailability.AVAILABLE, holder.availability.value)
    }

    @Test
    fun `an exception from the block propagates and leaves the queue available`() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { holder.use { throw IllegalArgumentException("block") } }
        }
        assertEquals(QueueAvailability.AVAILABLE, holder.availability.value)
    }

    @Test
    fun `deleteUnreadable removes the file and its sidecars and reopens empty`() = runBlocking {
        writeUnreadableFile()
        broken = true
        assertNull(count())
        broken = false

        holder.deleteUnreadable()

        // The new database may have sidecars of its own, but none of the old ones.
        sidecars.forEach { assertFalse(it.name, it.exists() && it.readText() == "not a database") }
        assertEquals(QueueAvailability.AVAILABLE, holder.availability.value)
        assertEquals(0, count())
    }

    @Test
    fun `deleteUnreadable leaves a readable queue alone`() = runBlocking {
        insert()

        holder.deleteUnreadable()

        assertEquals(1, count())
    }

    // Issue #4421: a failed open may have been temporary.
    @Test
    fun `deleteUnreadable keeps a queue that opens again after a failure`() = runBlocking {
        insert()
        opened.single().close()
        var failures = 1
        val second = QueueDatabaseHolder(
            dbFile = dbFile,
            opener = {
                if (failures-- > 0) error("the keystore did not answer")
                Room.databaseBuilder(context, QueueDatabase::class.java, dbFile.absolutePath)
                    .build()
                    .also { opened += it }
            },
            dispatcher = Dispatchers.IO
        )
        assertNull(second.use { })
        assertEquals(QueueAvailability.UNAVAILABLE, second.availability.value)

        second.deleteUnreadable()

        assertEquals(1, second.use { it.pendingWriteDao().countByOwner("p1:1") })
        assertEquals(QueueAvailability.AVAILABLE, second.availability.value)
    }

    @Test
    fun `deleteUnreadable deletes a queue that still cannot be opened`() = runBlocking {
        writeUnreadableFile()
        broken = true
        assertNull(count())

        holder.deleteUnreadable()

        (sidecars + dbFile).forEach { assertFalse(it.name, it.exists()) }
    }

    @Test
    fun `deleteUnreadable before first use does not delete a file that opens`() = runBlocking {
        insert()
        opened.single().close()
        val second = QueueDatabaseHolder(
            dbFile = dbFile,
            opener = {
                Room.databaseBuilder(context, QueueDatabase::class.java, dbFile.absolutePath)
                    .build()
                    .also { opened += it }
            },
            dispatcher = Dispatchers.IO
        )

        second.deleteUnreadable()

        assertEquals(1, second.use { it.pendingWriteDao().countByOwner("p1:1") })
    }

    @Test
    fun `wipe clears all tables of a readable queue`() = runBlocking {
        insert()
        holder.use {
            it.recoveryDao().insert(recoveryEntry())
            it.recoveryDao().addDropped("p1:1", 2)
        }

        holder.wipe()

        assertEquals(0, count())
        assertEquals(0, holder.use { it.recoveryDao().countByOwner("p1:1") })
        assertEquals(0, holder.use { it.recoveryDao().droppedCount("p1:1") })
    }

    @Test
    fun `wipe deletes a file that cannot be opened`() = runBlocking {
        writeUnreadableFile()
        broken = true

        holder.wipe()

        (sidecars + dbFile).forEach { assertFalse(it.name, it.exists()) }
        assertEquals(QueueAvailability.AVAILABLE, holder.availability.value)
    }

    @Test
    fun `wipe throws when the data cannot be removed`() {
        dbFile.mkdirs()
        File(dbFile, "child").writeText("x")
        broken = true

        assertThrows(IOException::class.java) { runBlocking { holder.wipe() } }
        assertTrue(dbFile.exists())
        assertEquals(QueueAvailability.UNAVAILABLE, holder.availability.value)
    }
}
