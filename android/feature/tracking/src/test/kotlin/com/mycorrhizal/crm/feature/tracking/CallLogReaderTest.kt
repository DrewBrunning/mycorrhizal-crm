package com.mycorrhizal.crm.feature.tracking

import android.content.ContentResolver
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CallLog
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CallLogReaderTest {

    private val contentResolver = mockk<ContentResolver>()
    private val reader = CallLogReader(contentResolver)

    private val fullProjection = arrayOf(
        CallLog.Calls.NUMBER,
        CallLog.Calls.TYPE,
        CallLog.Calls.DATE,
        CallLog.Calls.DURATION,
        CallLog.Calls.CACHED_NAME
    )

    @Test
    fun `readSince maps cursor rows to CallLogEntry`() {
        val cursor = MatrixCursor(fullProjection).apply {
            addRow(arrayOf<Any>("+15551234567", CallLog.Calls.INCOMING_TYPE, 1_000L, 42L, "Jane"))
        }
        every {
            contentResolver.query(any(), fullProjection, any(), any(), any())
        } returns cursor

        val entries = reader.readSince(sinceMillis = 0L)

        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals("+15551234567", entry.number)
        assertEquals(CallLog.Calls.INCOMING_TYPE, entry.type)
        assertEquals(1_000L, entry.timestampMillis)
        assertEquals(42L, entry.durationSeconds)
        assertEquals("Jane", entry.cachedName)
    }

    @Test
    fun `a missing CACHED_NAME column maps to a null name`() {
        val projectionWithoutName = arrayOf(
            CallLog.Calls.NUMBER,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION
        )
        val cursor = MatrixCursor(projectionWithoutName).apply {
            addRow(arrayOf<Any>("+15551234567", CallLog.Calls.MISSED_TYPE, 2_000L, 0L))
        }
        every {
            contentResolver.query(any(), fullProjection, any(), any(), any())
        } returns cursor

        val entries = reader.readSince(sinceMillis = 0L)

        assertNull(entries.single().cachedName)
    }

    @Test
    fun `a null cursor from the provider is an empty list`() {
        every {
            contentResolver.query(any(), fullProjection, any(), any(), any())
        } returns null

        val entries = reader.readSince(sinceMillis = 0L)

        assertTrue(entries.isEmpty())
    }

    @Test
    fun `a missing READ_CALL_LOG grant (SecurityException) is an empty list, not a crash`() {
        every {
            contentResolver.query(any(), fullProjection, any(), any(), any())
        } throws SecurityException("Permission Denial: reading com.android.providers.contacts")

        val entries = reader.readSince(sinceMillis = 0L)

        assertTrue(entries.isEmpty())
    }

    // Issue #4223: the call log provider throws "Invalid token LIMIT" when the
    // cap is smuggled into the sort order; it has to travel in the URI.
    @Test
    fun `the row cap is a query parameter, not part of the sort order`() {
        val uri = slot<Uri>()
        val sortOrder = slot<String>()
        every {
            contentResolver.query(capture(uri), fullProjection, any(), any(), capture(sortOrder))
        } returns null

        reader.readSince(sinceMillis = 0L, limit = 7)

        assertEquals("${CallLog.Calls.DATE} DESC", sortOrder.captured)
        assertEquals("7", uri.captured.getQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY))
        assertEquals(CallLog.Calls.CONTENT_URI.path, uri.captured.path)
    }

    @Test
    fun `without a limit the query carries no row cap`() {
        val uri = slot<Uri>()
        every {
            contentResolver.query(capture(uri), fullProjection, any(), any(), any())
        } returns null

        reader.readSince(sinceMillis = 1L)

        assertNull(uri.captured.getQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY))
    }
}
