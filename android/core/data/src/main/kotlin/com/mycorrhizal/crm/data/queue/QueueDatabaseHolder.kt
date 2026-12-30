package com.mycorrhizal.crm.data.queue

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.mycorrhizal.crm.data.local.RoomDatabaseRecovery
import com.mycorrhizal.crm.data.local.RoomPassphraseStore
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class QueueAvailability { AVAILABLE, UNAVAILABLE }

/**
 * Opens [QueueDatabase] on first use, off the main thread. A failed open or migration keeps the
 * file and reports [QueueAvailability.UNAVAILABLE], so the rest of the app carries on; the next use
 * tries again. Only [wipe] and [deleteUnreadable] ever delete the file.
 */
@Singleton
class QueueDatabaseHolder @VisibleForTesting constructor(
    private val dbFile: File,
    private val opener: () -> QueueDatabase,
    private val dispatcher: CoroutineDispatcher
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        passphraseStore: Lazy<RoomPassphraseStore>
    ) : this(
        dbFile = context.getDatabasePath(QueueDatabase.NAME),
        // # pragma: no cover — needs a real Android Keystore; see QueueDatabaseEncryptionTest
        opener = { QueueDatabase.build(context, passphraseStore.get().getOrCreate()) },
        dispatcher = Dispatchers.IO
    )

    private val mutex = Mutex()

    /** Guarded by [mutex]; once open it stays open for the life of the process. */
    private var database: QueueDatabase? = null

    private val state = MutableStateFlow(QueueAvailability.AVAILABLE)

    /** [QueueAvailability.AVAILABLE] until an open fails. */
    val availability: StateFlow<QueueAvailability> = state.asStateFlow()

    /** Runs [block] on the database, or returns null without running it when it cannot be opened. */
    suspend fun <T> use(block: suspend (QueueDatabase) -> T): T? {
        val db = locked { openOrNull() } ?: return null
        return block(db)
    }

    /**
     * Removes everything: clears the tables, or deletes a file that cannot be opened. Throws when
     * the data could not be removed, so the caller can record that a wipe is still owed.
     */
    suspend fun wipe() {
        locked {
            val db = openOrNull()
            if (db != null) {
                db.clearAllTables()
            } else {
                deleteFiles()
                state.value = QueueAvailability.AVAILABLE
            }
        }
    }

    /**
     * The user's choice to give up a queue that cannot be read: deletes the file and its sidecars,
     * then opens a new one. Does nothing to a database that opens.
     */
    suspend fun deleteUnreadable() {
        locked {
            // Always tried, whatever the last attempt said: a failed open may have been temporary.
            val readable = openOrNull() != null
            if (!readable) {
                deleteFiles()
                state.value = QueueAvailability.AVAILABLE
                openOrNull()
            }
        }
    }

    private suspend fun <T> locked(action: () -> T): T =
        withContext(dispatcher) { mutex.withLock { action() } }

    // detekt(TooGenericExceptionCaught): a wrong key, a corrupt file, a failed migration and a
    // Keystore failure surface as unrelated exception types, and all of them mean "unavailable".
    @Suppress("TooGenericExceptionCaught")
    private fun openOrNull(): QueueDatabase? {
        database?.let { return it }
        var candidate: QueueDatabase? = null
        return try {
            candidate = opener()
            // Room opens lazily, and SQLCipher only notices a wrong key once a page is read.
            candidate.openHelper.writableDatabase
                .query("SELECT count(*) FROM sqlite_master")
                .use { it.moveToFirst() }
            database = candidate
            state.value = QueueAvailability.AVAILABLE
            candidate
        } catch (e: Exception) {
            markUnavailable(candidate, e)
        } catch (e: LinkageError) {
            // The SQLCipher native library did not load.
            markUnavailable(candidate, e)
        }
    }

    private fun markUnavailable(candidate: QueueDatabase?, cause: Throwable): QueueDatabase? {
        // The type only: nothing that could carry queued content reaches the log.
        Log.e(TAG, "The unsent-items database failed to open: ${cause.javaClass.name}")
        candidate?.close()
        state.value = QueueAvailability.UNAVAILABLE
        return null
    }

    private fun deleteFiles() {
        RoomDatabaseRecovery.deleteDatabaseFiles(dbFile)
        val left = listOf("", "-journal", "-wal", "-shm").filter { File(dbFile.path + it).exists() }
        if (left.isNotEmpty()) throw IOException("The unsent-items database could not be deleted")
    }

    private companion object {
        const val TAG = "QueueDatabaseHolder"
    }
}
