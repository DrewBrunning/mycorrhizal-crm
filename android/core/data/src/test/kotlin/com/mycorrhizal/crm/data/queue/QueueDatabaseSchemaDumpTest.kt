package com.mycorrhizal.crm.data.queue

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.model.MoshiProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Pins the committed queue schema dump, which future migration tests start from. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QueueDatabaseSchemaDumpTest {

    @Test
    fun `the committed schema dump matches the generated database identity`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = inMemoryQueueDatabase()
        val runtimeHash = try {
            db.openHelper.writableDatabase
                .query("SELECT identity_hash FROM room_master_table")
                .use { cursor ->
                    check(cursor.moveToFirst()) { "room_master_table has no identity row" }
                    cursor.getString(0)
                }
        } finally {
            db.close()
        }

        val asset = "${QueueDatabase::class.qualifiedName}/$QUEUE_DB_VERSION.json"
        val json = context.assets.open(asset).bufferedReader().readText()
        val root = MoshiProvider.get().adapter(Any::class.java).fromJson(json) as Map<*, *>

        assertEquals((root["database"] as Map<*, *>)["identityHash"], runtimeHash)
    }
}
