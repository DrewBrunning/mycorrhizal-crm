package com.mycorrhizal.crm.data.repository

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.model.network.ContactNotesResponse
import com.mycorrhizal.crm.model.network.Gift
import com.mycorrhizal.crm.model.network.GiftsPage
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.OccasionEvent
import com.mycorrhizal.crm.model.network.OccasionEventAttendeeView
import com.mycorrhizal.crm.model.network.OccasionEventsResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog

/**
 * Issue #3361 S7 TC1: cached values live only in the database. The database is in memory here (in
 * the app it is SQLCipher-encrypted, see RoomCacheEncryptionTest), so no file and no log line may
 * carry them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflineCachePrivacyTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase
    private val apiClient = mockk<ApiClient>()
    private val output = ByteArrayOutputStream()
    private val realOut = System.out
    private val realErr = System.err

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        ShadowLog.clear()
        System.setOut(PrintStream(output, true))
        System.setErr(PrintStream(output, true))
    }

    @After
    fun teardown() {
        System.setOut(realOut)
        System.setErr(realErr)
        db.close()
    }

    private fun logLines(): List<String> = ShadowLog.getLogs().map {
        "${it.tag} ${it.msg} ${it.throwable?.stackTraceToString().orEmpty()}"
    } + output.toString().lines()

    private fun filesContaining(marker: String): List<File> =
        listOfNotNull(context.filesDir.parentFile, context.cacheDir, context.externalCacheDir)
            .flatMap { root -> root.walkTopDown().filter { it.isFile }.toList() }
            .distinctBy { it.canonicalPath }
            .filter { marker in it.readBytes().toString(Charsets.UTF_8) }

    @Test
    fun `cached and served note, gift and event text reaches no log and no file`() = runTest {
        val offline = Result.failure<Nothing>(ApiError.Network(java.io.IOException("offline")))
        coEvery {
            apiClient.listContactNotes(5, any(), any(), any(), any(), any(), any())
        } returns Result.success(
            ContactNotesResponse(notes = listOf(Note(id = 1, content = MARKER, contactId = 5)))
        )
        coEvery { apiClient.listGifts(any(), any(), any()) } returns Result.success(
            GiftsPage(gifts = listOf(Gift(id = "g1", entityId = "c1", description = MARKER)))
        )
        coEvery { apiClient.listOccasionEvents(any(), any(), any()) } returns Result.success(
            OccasionEventsResponse(
                occasionEvents = listOf(
                    OccasionEvent(
                        id = "e1",
                        title = MARKER,
                        notes = MARKER,
                        attendees = listOf(
                            OccasionEventAttendeeView(
                                id = "a1",
                                entityId = "u1",
                                contactName = MARKER
                            )
                        )
                    )
                )
            )
        )
        val notes = NoteRepositoryImpl(apiClient, db.cachedNoteDao())
        val gifts = GiftRepositoryImpl(apiClient, db.cachedGiftDao())
        val events = OccasionEventRepositoryImpl(apiClient, db.cachedOccasionEventDao())
        notes.listForContact(5)
        gifts.listForContact("c1")
        events.list()

        coEvery {
            apiClient.listContactNotes(5, any(), any(), any(), any(), any(), any())
        } returns offline
        coEvery { apiClient.listGifts(any(), any(), any()) } returns offline
        coEvery { apiClient.listOccasionEvents(any(), any(), any()) } returns offline
        assertEquals(MARKER, notes.listForContact(5).getOrThrow().notes.single().content)
        assertEquals(MARKER, gifts.listForContact("c1").getOrThrow().single().description)
        assertEquals(MARKER, events.list().getOrThrow().single().title)

        assertTrue(logLines().none { MARKER in it })
        assertEquals(emptyList<File>(), filesContaining(MARKER))
    }

    @Test
    fun `the checks do see a leak`() {
        Log.d("probe", MARKER)
        File(context.cacheDir, "probe.txt").writeText(MARKER)

        assertTrue(logLines().any { MARKER in it })
        assertEquals(listOf("probe.txt"), filesContaining(MARKER).map { it.name })
    }

    private companion object {
        const val MARKER = "zq-private-marker-7f3a"
    }
}
