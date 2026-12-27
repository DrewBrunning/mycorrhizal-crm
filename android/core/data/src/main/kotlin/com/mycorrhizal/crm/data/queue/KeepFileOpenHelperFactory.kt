package com.mycorrhizal.crm.data.queue

import androidx.sqlite.db.SupportSQLiteOpenHelper
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper

/**
 * SQLCipher's `SupportOpenHelperFactory` with one difference: a file it cannot read is kept.
 * That factory installs `DefaultDatabaseErrorHandler`, which **deletes** the database on a wrong
 * key or a corrupt page, and offers no way to replace it. `SupportSQLiteOpenHelper.Callback`'s
 * `onCorruption` is never consulted by SQLCipher, so overriding it would not help.
 */
internal class KeepFileOpenHelperFactory(
    private val passphrase: ByteArray,
) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        KeepFileOpenHelper(configuration, passphrase)
}

private class KeepFileOpenHelper(
    configuration: SupportSQLiteOpenHelper.Configuration,
    passphrase: ByteArray,
) : SupportSQLiteOpenHelper {

    private val callback = configuration.callback

    private val helper = object : SQLiteOpenHelper(
        configuration.context,
        configuration.name,
        passphrase,
        null,
        callback.version,
        0,
        DatabaseErrorHandler { _, exception -> throw exception },
        null,
        false,
    ) {
        override fun onConfigure(db: SQLiteDatabase) = callback.onConfigure(db)

        override fun onCreate(db: SQLiteDatabase) = callback.onCreate(db)

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
            callback.onUpgrade(db, oldVersion, newVersion)

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
            callback.onDowngrade(db, oldVersion, newVersion)

        override fun onOpen(db: SQLiteDatabase) = callback.onOpen(db)
    }

    override val databaseName: String?
        get() = helper.databaseName

    override val writableDatabase
        get() = helper.writableDatabase

    override val readableDatabase
        get() = helper.readableDatabase

    override fun setWriteAheadLoggingEnabled(enabled: Boolean) = helper.setWriteAheadLoggingEnabled(enabled)

    override fun close() = helper.close()
}
