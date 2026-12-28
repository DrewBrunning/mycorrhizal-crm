package com.mycorrhizal.crm.e2e

import android.util.Log
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR 0052 phase 1 end to end (issue #4331): notes and activities written without a server are
 * kept on the phone and sent later, once. The server's state is checked through its API.
 *
 * "Offline" is the [FaultProxy] going away, and for the no-network scenarios the device's wifi and
 * data going off as well (see [setDeviceNetwork] for where that applies). An instrumentation test runs inside the app's process and cannot kill
 * it, so the "app killed" scenario reopens what a new process would read: the queue file, through
 * a second connection, and a recreated activity.
 */
@RunWith(AndroidJUnit4::class)
class OfflineQueueE2eTest : OfflineQueueE2eBase() {

    private val givenName = uniqueName("Queue")
    private val surname = "Contact"
    private val displayName = "$givenName $surname"
    private lateinit var contact: E2eBackend.SeedContact

    @Before
    fun openSeededContact() {
        contact = createTestContact(givenName, surname)
        openContactDetail(givenName, displayName)
    }

    @Test
    fun writtenOfflineIsSentLaterExactlyOnceAndNeverStoredInPlainText() {
        val note = marker("note")
        val activity = marker("activity")
        shell("logcat -c")
        setDeviceNetwork(false)
        goOffline()

        openEntries("Notes")
        saveNote(note)
        waitFor(unsentRow(note))
        clickBack()
        openEntries("Activities")
        saveActivity(activity)
        waitFor(unsentRow(activity))
        assertEquals(2, queuedCount())
        assertNotStoredInPlainText(note, activity)

        restoreNetwork()
        goOnline()
        drainUntil { queuedCount() == 0 }

        assertServerNotes(note)
        assertChosenDate(backend.notes(contact.id).single())
        assertChosenDate(serverActivities(activity).single())
        waitForTextGone("Waiting to send")
        assertNotStoredInPlainText(note, activity)
    }

    @Test
    fun aLostAnswerIsRetriedWithoutADuplicate() {
        val note = marker("lost")
        openEntries("Notes")
        proxy.dropNextAnswer(Regex("/notes$"))

        saveNote(note)
        drainUntil { queuedCount() == 0 }

        val creates = proxy.requests.filter { it.method == "POST" && it.path.endsWith("/notes") }
        assertTrue("the create must have been retried: $creates", creates.size >= 2)
        assertNotNull(creates.first().idempotencyKey)
        assertEquals(1, creates.map { it.idempotencyKey }.distinct().size)
        assertServerNotes(note)
    }

    @Test
    fun anUnsentNoteIsStillThereAfterARestartOfflineAndAnotherCanBeSaved() {
        val first = marker("first")
        val second = marker("second")
        setDeviceNetwork(false)
        goOffline()
        openEntries("Notes")
        saveNote(first)
        waitFor(unsentRow(first))

        compose.activityRule.scenario.recreate()

        assertEquals(1, queuedCount())
        waitFor(unsentRow(first))
        saveNote(second)
        waitFor(unsentRow(second))
        waitFor(unsentRow(first))

        restoreNetwork()
        goOnline()
        drainUntil { queuedCount() == 0 }
        assertServerNotes(first, second)
    }

    @Test
    fun aRevokedSessionKeepsTheNoteAndTheNextSignInSendsItOnce() {
        val note = marker("expiry")
        openEntries("Notes")
        goOffline()
        saveNote(note)
        waitFor(unsentRow(note))

        assertTrue("expected the app's session to be revoked", backend.revokeOtherSessions() >= 1)
        goOnline()
        drainUntil {
            compose.onAllNodes(hasText("Sign in")).fetchSemanticsNodes().isNotEmpty()
        }
        assertServerNotes()
        assertEquals("an expiry must keep the unsent note", 1, queuedCount())

        signIn()
        drainUntil { queuedCount() == 0 }
        assertServerNotes(note)
    }

    @Test
    fun signingOutNeedsTheLossAcceptedAndThenEmptiesTheQueue() {
        val note = marker("signout")
        openEntries("Notes")
        goOffline()
        saveNote(note)
        waitFor(unsentRow(note))
        clickBack()
        clickBack()
        navigateViaDrawer("Settings")
        waitForTag("settings-log-out")
        compose.onNodeWithTag("settings-log-out").performScrollTo().performClick()
        waitForText("Delete unsent data?")

        val confirm = hasText("Log out") and hasClickAction() and hasAnyAncestor(isDialog())
        compose.onNode(confirm).assertIsNotEnabled()
        clickTextWhenStable("I understand that this cannot be undone")
        compose.onNode(confirm).assertIsEnabled().performClick()

        waitForText("Sign in")
        assertEquals(0, queuedCount())
        assertEquals(0, queuedCount("recovery_entries"))
        goOnline()
        assertServerNotes()
    }

    @Test
    fun aNoteForAContactDeletedElsewhereIsShownAsNotSavedWithItsText() {
        val note = marker("deleted")
        openEntries("Notes")
        goOffline()
        saveNote(note)
        waitFor(unsentRow(note))

        backend.deleteContact(contact.id)
        goOnline()
        drainUntil { proxy.requests.any { it.method == "POST" && it.path.endsWith("/notes") } }

        openUnsentScreen()
        waitFor(unsentRow(note, state = "Not saved"), TIMEOUT_MS)
        backend.restoreContact(contact.id)
        assertServerNotes()
    }

    @Test
    fun aDiscardedNoteSavedAgainFromPossibleLossesExistsOnce() {
        val note = marker("discard")
        openEntries("Notes")
        goOffline()
        saveNote(note)
        waitFor(unsentRow(note))

        openUnsentScreen()
        compose.onNode(unsentRow(note)).performClick()
        clickTextWhenStable("Discard")
        waitForText("Discard this note?")
        // The sheet is a dialog window too; the confirmation is the one on top.
        compose.onAllNodes(hasText("Discard") and hasClickAction() and hasAnyAncestor(isDialog()))
            .onLast()
            .performClick()
        waitForText("Nothing is waiting to be sent.")
        assertEquals(0, queuedCount())

        goOnline()
        val lost = hasText("You discarded it on", substring = true)
        waitFor(lost)
        compose.onNode(lost and hasClickAction()).performClick()
        clickTextWhenStable("Save again")
        waitForText("Create note")
        waitForText(note)
        clickTextUntil("Create note", hasText("Possible losses"))

        drainUntil { backend.noteContents(contact.id).isNotEmpty() && queuedCount() == 0 }
        assertServerNotes(note)
    }

    private fun marker(label: String) =
        "zzq-$label-${UUID.randomUUID().toString().replace("-", "").take(12)}"

    private fun assertServerNotes(vararg contents: String) =
        assertEquals(contents.sorted(), backend.noteContents(contact.id).sorted())

    /** A day picked without a time is stored as that day's UTC midnight, the app's convention. */
    private fun assertChosenDate(entry: JSONObject) = assertEquals(
        Instant.parse("${DATE}T00:00:00Z"),
        OffsetDateTime.parse(entry.getString("date")).toInstant()
    )

    /**
     * No [texts] in logcat or in any file of the app, WorkManager's database included. Each search
     * first has to find a planted control, so a broken one cannot pass.
     */
    private fun assertNotStoredInPlainText(vararg texts: String) {
        val control = marker("control")
        Log.i("OfflineQueueE2e", control)
        val planted = File(appContext.cacheDir, "e2e-control").apply { writeText(control) }
        try {
            val logcat = String(shell("logcat -d"), Charsets.ISO_8859_1)
            assertTrue("the logcat search does not work", control in logcat)
            texts.forEach { assertTrue("unsent text in logcat", it !in logcat) }

            val roots = listOfNotNull(appContext.dataDir, appContext.getExternalFilesDir(null))
            val files = roots.flatMap { root -> root.walkTopDown().filter { it.isFile }.toList() }
            assertTrue(
                "WorkManager's database was not among the files searched",
                files.any { it.name == "androidx.work.workdb" }
            )
            var controlSeen = false
            files.forEach { file ->
                val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@forEach
                val narrow = String(bytes, Charsets.ISO_8859_1)
                val wide = String(bytes, Charsets.UTF_16LE)
                controlSeen = controlSeen || control in narrow
                texts.forEach {
                    assertTrue("unsent text in ${file.path}", it !in narrow && it !in wide)
                }
            }
            assertTrue("the file search does not work", controlSeen)
        } finally {
            planted.delete()
        }
    }
}
