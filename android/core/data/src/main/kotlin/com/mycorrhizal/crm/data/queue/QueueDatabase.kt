package com.mycorrhizal.crm.data.queue

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

const val QUEUE_DB_VERSION = 1

/** Every step up to [QUEUE_DB_VERSION] needs an entry here (`QueueDatabaseConfigTest`). */
val QUEUE_MIGRATIONS: List<Migration> = emptyList()

/**
 * ADR 0052: the only copy of text the user typed offline, so it is not part of `AppDatabase`.
 * That database is a rebuildable cache; this one has hand-written migrations only, is kept when it
 * fails to open, and is left alone by a session expiry and a cache rebuild. Reach it through
 * [QueueDatabaseHolder].
 */
@Database(
    entities = [PendingWrite::class, RecoveryEntry::class, RecoveryDropped::class],
    version = QUEUE_DB_VERSION,
    exportSchema = true,
)
abstract class QueueDatabase : RoomDatabase() {

    abstract fun pendingWriteDao(): PendingWriteDao

    abstract fun recoveryDao(): RecoveryDao

    companion object {
        const val NAME = "mycorrhizal-queue.db"

        /**
         * Builds the SQLCipher database under the cache's [passphrase]. There was never a plaintext
         * version, so nothing is converted. Opening is Room's usual lazy open.
         *
         * SQLCipher's default corruption handler leaves an encrypted file alone, which this
         * database depends on; `QueueDatabaseEncryptionTest` fails if that ever changes.
         */
        @Suppress("SpreadOperator") // Room's addMigrations is vararg-only.
        fun build(context: Context, passphrase: String, name: String = NAME): QueueDatabase {
            System.loadLibrary("sqlcipher")
            return Room.databaseBuilder(context, QueueDatabase::class.java, name)
                .openHelperFactory(SupportOpenHelperFactory(passphrase.toByteArray()))
                .addMigrations(*QUEUE_MIGRATIONS.toTypedArray())
                .build()
        }
    }
}
