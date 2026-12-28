package com.mycorrhizal.crm.e2e

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToLog
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.mycorrhizal.crm.data.local.RoomPassphraseStore
import com.mycorrhizal.crm.data.queue.QueueDatabase
import com.mycorrhizal.crm.feature.tracking.PendingWriteWorker
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before

/**
 * The offline queue's E2E harness (issue #4331): the app signs in through a [FaultProxy], so a test
 * can take the server away without changing the address its queued rows belong to.
 */
abstract class OfflineQueueE2eBase : E2eBaseTest() {

    internal val proxy = FaultProxy(E2eConfig.serverUrl)

    private val activityIds = mutableSetOf<Long>()

    protected val appContext
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    override fun e2eSetUp() {
        proxy.up()
        backend.registerSeedUser()
        backend.login()
        backend.cleanupTestContacts()
        clearSession()
        signIn()
    }

    /** Runs before the base teardown, which needs the network back. */
    @After
    fun offlineQueueTearDown() {
        restoreNetwork()
        // Forgetting the proxy's profile also erases its queue.
        runBlocking { compose.activity.sessionManager.clearSession(keepServerUrl = false) }
        activityIds.forEach { id -> runCatching { backend.deleteActivity(id) } }
        proxy.close()
    }

    protected fun signIn() {
        loginViaUi(serverUrl = proxy.url)
        // Nothing is queued until the server has said how long it keeps idempotency keys.
        compose.waitUntil(TIMEOUT_MS) {
            runBlocking { compose.activity.sessionManager.queueOwner()?.retentionHours } != null
        }
    }

    /** Wifi and data back on, and the harness's own connections to the server opened afresh. */
    protected fun restoreNetwork() {
        setDeviceNetwork(true)
        compose.waitUntil(TIMEOUT_MS) {
            backend.dropConnections()
            backend.isReachable()
        }
    }

    protected fun goOffline() = proxy.down()

    protected fun goOnline() = proxy.up()

    /** The server's activities with [title]; they are deleted again in teardown. */
    protected fun serverActivities(title: String) = backend.listAllActivities(true)
        .filter { it.optString("title") == title }
        .onEach { activityIds += it.getLong("ID") }

    /** Runs the real [PendingWriteWorker], again if need be, until [done]. */
    protected fun drainUntil(done: () -> Boolean) {
        var lastRun = 0L
        compose.waitUntil(TIMEOUT_MS) {
            if (System.currentTimeMillis() - lastRun > WORKER_EVERY_MS) {
                lastRun = System.currentTimeMillis()
                WorkManager.getInstance(appContext).enqueueUniqueWork(
                    "e2e-queue-${UUID.randomUUID()}",
                    ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<PendingWriteWorker>().build()
                )
            }
            done()
        }
    }

    /** Rows of [table] in the queue database, read by a second, independent connection. */
    protected fun queuedCount(table: String = "pending_writes"): Int {
        val db = QueueDatabase.build(appContext, RoomPassphraseStore(appContext).getOrCreate())
        return try {
            db.openHelper.writableDatabase.query("SELECT count(*) FROM $table").use {
                it.moveToFirst()
                it.getInt(0)
            }
        } finally {
            db.close()
        }
    }

    /** Opens the contact's Notes or Activities row, which reads "<label> · <count>". */
    protected fun openEntries(label: String) {
        val row = hasText("$label · ", substring = true) and hasClickAction()
        scrollToNodeWhenStable("contact-detail-list", row)
        try {
            compose.waitUntil(TIMEOUT_MS) { runCatching { compose.onNode(row).performClick() }.isSuccess }
        } catch (e: ComposeTimeoutException) {
            compose.onRoot(useUnmergedTree = false).printToLog("OfflineQueueTree")
            compose.onNode(row).performClick()
            throw e
        }
    }

    private fun typeInto(label: String, text: String) {
        val field = hasText(label) and hasSetTextAction()
        waitFor(field)
        compose.onNode(field).performTextClearance()
        compose.onNode(field).performTextInput(text)
    }

    /** From the contact's Notes list: a new note with [content] on [date] (yyyy-MM-dd). */
    protected fun saveNote(content: String, date: String = DATE) {
        clickContentDescription("New note")
        typeInto("Note", content)
        typeInto("Date", date)
        clickTextUntil("Create note", hasContentDescription("New note"))
    }

    /** From the contact's Activities list: a new activity with [title] on [date]. */
    protected fun saveActivity(title: String, date: String = DATE) {
        clickContentDescription("New activity")
        typeInto("Title", title)
        typeInto("Date", date)
        clickTextUntil("Create activity", hasContentDescription("New activity"))
    }

    /** An unsent row: its spoken label carries the kind, the text and the state. */
    protected fun unsentRow(text: String, state: String = "Waiting to send") =
        hasText(text, substring = true) and hasText(state, substring = true)

    protected fun openUnsentScreen() {
        backToDrawerDestination()
        navigateViaDrawer("Data")
        waitForTag("unsent-items")
        compose.waitUntil(TIMEOUT_MS) {
            runCatching {
                compose.onNodeWithTag("unsent-items").performScrollTo().performClick()
            }.isSuccess
        }
        waitForText("Possible losses")
    }

    private fun backToDrawerDestination() {
        repeat(MAX_BACK) {
            val menu = compose.onAllNodes(hasContentDescription("Menu")).fetchSemanticsNodes()
            if (menu.isNotEmpty()) return
            clickBack()
            compose.waitForIdle()
        }
    }

    protected fun waitForTagAbsent(tag: String) = compose.waitUntil(TIMEOUT_MS) {
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty()
    }

    protected companion object {
        const val TIMEOUT_MS = 60_000L
        const val DATE = "2026-03-05"
        private const val WORKER_EVERY_MS = 3_000L
        private const val MAX_BACK = 4
    }
}
