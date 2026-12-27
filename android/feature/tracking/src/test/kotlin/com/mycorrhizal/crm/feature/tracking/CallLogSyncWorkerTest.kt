package com.mycorrhizal.crm.feature.tracking

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CallLog
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.PendingInteraction
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import com.mycorrhizal.crm.domain.repository.TrackingSettingsRepository
import com.mycorrhizal.crm.model.network.ContactSummary
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/**
 * CallLogSyncWorker builds its own CallLogReader(applicationContext.contentResolver)
 * internally rather than taking one injected, so its input is controlled via
 * ShadowContentResolver.setCursor against the real applicationContext's
 * resolver -- not by mocking ContentResolver directly (see CallLogReaderTest
 * for that simpler pattern, which only works because CallLogReader there is
 * constructed directly with a mocked resolver).
 *
 * Issue #721: the worker now also gates on the READ_CALL_LOG OS grant (granted
 * by default in setup; the denial path is its own test), so every test that
 * expects the provider to be read must grant it first.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CallLogSyncWorkerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun grantCallLogPermission() {
        Shadows.shadowOf(context as Application)
            .grantPermissions(android.Manifest.permission.READ_CALL_LOG)
    }

    private fun stubCallLog(rows: List<Array<Any?>>) {
        val columns = arrayOf(
            CallLog.Calls.NUMBER,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
            CallLog.Calls.CACHED_NAME
        )
        val provider = object : ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?
            ): Cursor {
                // Mirrors the real provider: newest first, capped by the URI's LIMIT.
                val limit = uri.getQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY)?.toInt()
                val newestFirst = rows.sortedByDescending { it[2] as Long }
                return MatrixCursor(columns).apply {
                    newestFirst.take(limit ?: rows.size).forEach { addRow(it) }
                }
            }
            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(
                uri: Uri,
                selection: String?,
                selectionArgs: Array<out String>?
            ): Int = 0
            override fun update(
                uri: Uri,
                values: ContentValues?,
                selection: String?,
                selectionArgs: Array<out String>?
            ): Int = 0
        }
        ShadowContentResolver.registerProviderInternal(CallLog.AUTHORITY, provider)
    }

    @Test
    fun `a disabled call-tracking opt-in short-circuits without querying the call log`() = runTest {
        val pendingInteractions = mockk<PendingInteractionRepository>(relaxed = true)
        val contacts = mockk<ContactRepository>(relaxed = true)
        val settings = mockk<TrackingSettingsRepository>()
        coEvery { settings.callTrackingEnabled() } returns false

        val worker = CallLogSyncWorker(
            appContext = context,
            workerParams = mockk(relaxed = true),
            pendingInteractionRepository = pendingInteractions,
            contactRepository = contacts,
            trackingSettings = settings
        )
        worker.doWork()

        coVerify(exactly = 0) { pendingInteractions.recordIfNew(any()) }
    }

    @Test
    fun `a missing READ_CALL_LOG grant is a no-op success, not a worker failure`() = runTest {
        Shadows.shadowOf(
            context as Application
        ).denyPermissions(android.Manifest.permission.READ_CALL_LOG)
        val pendingInteractions = mockk<PendingInteractionRepository>(relaxed = true)
        val contacts = mockk<ContactRepository>(relaxed = true)
        val settings = mockk<TrackingSettingsRepository>()
        coEvery { settings.callTrackingEnabled() } returns true
        coEvery { settings.lastCallLogTimestamp() } returns 500L

        val worker = CallLogSyncWorker(
            appContext = context,
            workerParams = mockk(relaxed = true),
            pendingInteractionRepository = pendingInteractions,
            contactRepository = contacts,
            trackingSettings = settings
        )
        val result = worker.doWork()

        // Missing grant = logged no-op, never a crash/retry (issue #721).
        assertTrue(result is androidx.work.ListenableWorker.Result.Success)
        coVerify(exactly = 0) { pendingInteractions.recordIfNew(any()) }
        coVerify(exactly = 0) { settings.setLastCallLogTimestamp(any()) }
    }

    @Test
    fun `an empty call log is a no-op and does not advance the watermark`() = runTest {
        stubCallLog(emptyList())
        val pendingInteractions = mockk<PendingInteractionRepository>(relaxed = true)
        val contacts = mockk<ContactRepository>(relaxed = true)
        val settings = mockk<TrackingSettingsRepository>()
        coEvery { settings.callTrackingEnabled() } returns true
        coEvery { settings.lastCallLogTimestamp() } returns 500L

        val worker = CallLogSyncWorker(
            appContext = context,
            workerParams = mockk(relaxed = true),
            pendingInteractionRepository = pendingInteractions,
            contactRepository = contacts,
            trackingSettings = settings
        )
        worker.doWork()

        coVerify(exactly = 0) { settings.setLastCallLogTimestamp(any()) }
    }

    @Test
    fun `records a matched incoming call, filters the unmatched one, and advances the watermark`() =
        runTest {
            stubCallLog(
                listOf(
                    arrayOf<Any?>("+15551234567", CallLog.Calls.INCOMING_TYPE, 5000L, 30L, "Jane"),
                    arrayOf<Any?>("+15559876543", CallLog.Calls.OUTGOING_TYPE, 7000L, 60L, null)
                )
            )
            val pendingInteractions = mockk<PendingInteractionRepository>(relaxed = true)
            val contacts = mockk<ContactRepository>()
            coEvery { contacts.findByPhone("+15551234567") } returns ContactSummary(id = 9)
            coEvery { contacts.findByPhone("+15559876543") } returns null
            val settings = mockk<TrackingSettingsRepository>(relaxed = true)
            coEvery { settings.callTrackingEnabled() } returns true
            coEvery { settings.lastCallLogTimestamp() } returns 0L

            val worker = CallLogSyncWorker(
                appContext = context,
                workerParams = mockk(relaxed = true),
                pendingInteractionRepository = pendingInteractions,
                contactRepository = contacts,
                trackingSettings = settings
            )
            val result = worker.doWork()

            assertTrue(result is androidx.work.ListenableWorker.Result.Success)
            coVerify {
                pendingInteractions.recordIfNew(
                    PendingInteraction(
                        timestampMillis = 5000L,
                        kind = InteractionCapture.KIND_CALL,
                        direction = InteractionCapture.DIR_INCOMING,
                        phoneNumber = "+15551234567",
                        matchedContactId = 9
                    )
                )
            }
            // Unknown number dropped by the capture policy (issue #1029).
            coVerify(exactly = 0) {
                pendingInteractions.recordIfNew(match { it.phoneNumber == "+15559876543" })
            }
            coVerify(exactly = 1) { settings.incrementFilteredUnknownCount() }
            coVerify { settings.setLastCallLogTimestamp(7000L) }
        }

    @Test
    fun `the include-unknown opt-in stages an unmatched call`() = runTest {
        stubCallLog(
            listOf(arrayOf<Any?>("+15559876543", CallLog.Calls.OUTGOING_TYPE, 7000L, 60L, null))
        )
        val pendingInteractions = mockk<PendingInteractionRepository>(relaxed = true)
        val contacts = mockk<ContactRepository>()
        coEvery { contacts.findByPhone("+15559876543") } returns null
        val settings = mockk<TrackingSettingsRepository>(relaxed = true)
        coEvery { settings.callTrackingEnabled() } returns true
        coEvery { settings.lastCallLogTimestamp() } returns 0L
        coEvery { settings.includeUnknownNumbers() } returns true

        CallLogSyncWorker(
            appContext = context,
            workerParams = mockk(relaxed = true),
            pendingInteractionRepository = pendingInteractions,
            contactRepository = contacts,
            trackingSettings = settings
        ).doWork()

        coVerify {
            pendingInteractions.recordIfNew(
                PendingInteraction(
                    timestampMillis = 7000L,
                    kind = InteractionCapture.KIND_CALL,
                    direction = InteractionCapture.DIR_OUTGOING,
                    phoneNumber = "+15559876543",
                    matchedContactId = null
                )
            )
        }
        coVerify(exactly = 0) { settings.incrementFilteredUnknownCount() }
    }

    @Test
    fun `a missed call maps to the missed direction`() = runTest {
        stubCallLog(
            listOf(arrayOf<Any?>("+15551234567", CallLog.Calls.MISSED_TYPE, 1000L, 0L, null))
        )
        val pendingInteractions = mockk<PendingInteractionRepository>(relaxed = true)
        val contacts = mockk<ContactRepository>(relaxed = true)
        coEvery { contacts.findByPhone(any()) } returns ContactSummary(id = 5)
        val settings = mockk<TrackingSettingsRepository>(relaxed = true)
        coEvery { settings.callTrackingEnabled() } returns true
        coEvery { settings.lastCallLogTimestamp() } returns 0L

        val worker = CallLogSyncWorker(
            appContext = context,
            workerParams = mockk(relaxed = true),
            pendingInteractionRepository = pendingInteractions,
            contactRepository = contacts,
            trackingSettings = settings
        )
        worker.doWork()

        coVerify {
            pendingInteractions.recordIfNew(
                PendingInteraction(
                    timestampMillis = 1000L,
                    kind = InteractionCapture.KIND_CALL,
                    direction = InteractionCapture.DIR_MISSED,
                    phoneNumber = "+15551234567",
                    matchedContactId = 5
                )
            )
        }
    }

    private fun sixtyCalls(): List<Array<Any?>> = (1..60).map {
        arrayOf<Any?>("+15551234567", CallLog.Calls.INCOMING_TYPE, it * 1000L, 30L, null)
    }

    /** Runs the worker over sixty calls and returns the timestamps it recorded. */
    private suspend fun recordedTimestamps(since: Long): List<Long> {
        stubCallLog(sixtyCalls())
        val recorded = mutableListOf<PendingInteraction>()
        val pendingInteractions = mockk<PendingInteractionRepository>(relaxed = true)
        coEvery { pendingInteractions.recordIfNew(capture(recorded)) } returns true
        val contacts = mockk<ContactRepository>()
        coEvery { contacts.findByPhone(any()) } returns ContactSummary(id = 9)
        val settings = mockk<TrackingSettingsRepository>(relaxed = true)
        coEvery { settings.callTrackingEnabled() } returns true
        coEvery { settings.lastCallLogTimestamp() } returns since

        CallLogSyncWorker(
            appContext = context,
            workerParams = mockk(relaxed = true),
            pendingInteractionRepository = pendingInteractions,
            contactRepository = contacts,
            trackingSettings = settings
        ).doWork()

        coVerify(exactly = 1) { settings.setLastCallLogTimestamp(60_000L) }
        return recorded.map { it.timestampMillis }.sorted()
    }

    @Test
    fun `a backlog larger than one page does not skip the oldest calls`() = runTest {
        assertEquals((1..60).map { it * 1000L }, recordedTimestamps(since = 1L))
    }

    @Test
    fun `the first run records only the newest fifty calls`() = runTest {
        assertEquals((11..60).map { it * 1000L }, recordedTimestamps(since = 0L))
    }

    @Test
    fun `the watermark is not stored when processing throws`() = runTest {
        stubCallLog(sixtyCalls())
        val pendingInteractions = mockk<PendingInteractionRepository>(relaxed = true)
        coEvery { pendingInteractions.recordIfNew(any()) } throws IllegalStateException("boom")
        val contacts = mockk<ContactRepository>()
        coEvery { contacts.findByPhone(any()) } returns ContactSummary(id = 9)
        val settings = mockk<TrackingSettingsRepository>(relaxed = true)
        coEvery { settings.callTrackingEnabled() } returns true
        coEvery { settings.lastCallLogTimestamp() } returns 1L
        val worker = CallLogSyncWorker(
            appContext = context,
            workerParams = mockk(relaxed = true),
            pendingInteractionRepository = pendingInteractions,
            contactRepository = contacts,
            trackingSettings = settings
        )

        val failure = runCatching { worker.doWork() }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        coVerify(exactly = 0) { settings.setLastCallLogTimestamp(any()) }
    }

    @Test
    fun `a row without a number is skipped but still passes the watermark`() = runTest {
        stubCallLog(
            listOf(
                arrayOf<Any?>(null, CallLog.Calls.INCOMING_TYPE, 9000L, 0L, null),
                arrayOf<Any?>("+15551234567", CallLog.Calls.VOICEMAIL_TYPE, 8000L, 0L, null)
            )
        )
        val pendingInteractions = mockk<PendingInteractionRepository>(relaxed = true)
        val contacts = mockk<ContactRepository>()
        coEvery { contacts.findByPhone(any()) } returns ContactSummary(id = 9)
        val settings = mockk<TrackingSettingsRepository>(relaxed = true)
        coEvery { settings.callTrackingEnabled() } returns true
        coEvery { settings.lastCallLogTimestamp() } returns 1L

        CallLogSyncWorker(
            appContext = context,
            workerParams = mockk(relaxed = true),
            pendingInteractionRepository = pendingInteractions,
            contactRepository = contacts,
            trackingSettings = settings
        ).doWork()

        coVerify(exactly = 1) {
            pendingInteractions.recordIfNew(match { it.direction == null })
        }
        coVerify(exactly = 1) { pendingInteractions.recordIfNew(any()) }
        coVerify { settings.setLastCallLogTimestamp(9000L) }
    }
}
