package com.mycorrhizal.crm.e2e

import android.content.Intent
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #3470: the authoring journeys that previously had no instrumented
 * coverage — share-to-note, weekly reminder recurrence + completion, a
 * relationship edge, circle membership and list search. Every server-side
 * assertion reads through [E2eBackend] so it proves the round trip, not just
 * that the UI changed a local field.
 */
@RunWith(AndroidJUnit4::class)
class AuthoringJourneysE2eTest : E2eBaseTest() {

    private val givenName = uniqueName("Author")
    private val surname = "Journey"
    private val displayName = "$givenName $surname"

    private lateinit var contact: E2eBackend.SeedContact
    private val createdCircles = mutableListOf<String>()

    @Before
    fun seedContact() {
        contact = createTestContact(givenName, surname)
    }

    @After
    fun removeCircles() {
        createdCircles.forEach { id -> runCatching { backend.deleteCircle(id) } }
        createdCircles.clear()
    }

    @Test
    fun sharedTextPickedAndSavedCreatesExactlyOneNote() {
        val shared = "Met at the conference — follow up on the grant ${UUID.randomUUID()}"
        deliverToRunningActivity(
            Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, shared)
        )

        waitForText("Share to…")
        waitForText(displayName)
        compose.onNodeWithText(displayName).performClick()

        // The note form is prefilled with the shared text and the picked contact.
        waitForText(shared)

        // A note needs a date and the form deliberately starts blank; take the picker's default
        // (today).
        clickContentDescription("Pick a date")
        waitForTag("date-picker-confirm")
        compose.onNodeWithTag("date-picker-confirm").performClick()

        clickTextUntil("Create note", hasText("Dashboard"))

        compose.waitUntil(DEFAULT_SERVER_TIMEOUT_MS) {
            backend.noteContents(contact.id) == listOf(shared)
        }
        assertEquals(listOf(shared), backend.noteContents(contact.id))
    }

    @Test
    fun weeklyReminderCompletionReschedulesSevenDaysAfterTheDueDate() {
        openContactDetail(givenName, displayName)
        openContactSection("Reminders")

        clickContentDescription("New reminder")
        waitForText("Message")
        replaceTextInField("Message", REMINDER_MESSAGE)
        clickTextWhenStable("Recurrence")
        waitForText("Weekly")
        clickTextWhenStable("Weekly")

        clickTextUntil("Create reminder", hasContentDescription("Complete reminder"))

        val seeded = waitForReminder(REMINDER_MESSAGE)
        assertEquals("weekly", seeded.optString("recurrence"))
        val dueAt = OffsetDateTime.parse(seeded.optString("remind_at"))

        clickContentDescription("Complete reminder")

        var rescheduled: JSONObject? = null
        compose.waitUntil(DEFAULT_SERVER_TIMEOUT_MS) {
            val current = backend.reminders(contact.id)
                .firstOrNull { it.optString("message") == REMINDER_MESSAGE }
            rescheduled = current
            current != null &&
                !current.optBoolean("completed") &&
                OffsetDateTime.parse(current.optString("remind_at"))
                    .isEqual(dueAt.plus(7, ChronoUnit.DAYS))
        }
        val next = requireNotNull(rescheduled)
        assertEquals("weekly", next.optString("recurrence"))
        assertEquals(
            dueAt.plus(7, ChronoUnit.DAYS).toInstant(),
            OffsetDateTime.parse(next.optString("remind_at")).toInstant()
        )
    }

    @Test
    fun relationshipAddedInTheUiIsAConfirmedEdgeOnTheServer() {
        val otherName = uniqueName("Related")
        openContactDetail(givenName, displayName)
        openContactSection("Relationships")

        clickContentDescription("New relationship")
        waitForText("Other contact name (optional)")
        compose.onNode(hasText("Other contact name", substring = true) and hasSetTextAction())
            .performTextInput(otherName)
        compose.onNodeWithTag("relationship-type").performScrollTo().performClick()
        waitForText("Spouse")
        clickTextWhenStable("Spouse")

        // The form replaces the list; its FAB returning is the signal that the
        // create round trip finished and the list is showing again.
        clickTextUntil("Create", hasContentDescription("New relationship"))

        compose.waitUntil(DEFAULT_SERVER_TIMEOUT_MS) {
            backend.relationshipEdges(
                contactUid = contact.uid,
                type = "spouse_of",
                status = "confirmed"
            ).size == 1
        }
        val edge = backend.relationshipEdges(
            contactUid = contact.uid,
            type = "spouse_of",
            status = "confirmed"
        ).single()
        assertEquals("confirmed", edge.optString("status"))
        assertEquals("spouse_of", edge.optString("type"))
    }

    @Test
    fun circleAddedInTheUiHasAServerSideMembership() {
        val circleName = uniqueName("Circle")
        val circleId = backend.createCircle(circleName)
        createdCircles += circleId

        openContactDetail(givenName, displayName)
        scrollToNodeWhenStable("contact-detail-list", hasText("Circles"))
        clickTextWhenStable("Add circle")
        waitForText(circleName)
        compose.onNodeWithText(circleName).performClick()

        compose.waitUntil(DEFAULT_SERVER_TIMEOUT_MS) {
            contact.uid in backend.circleMemberUids(circleId)
        }
        assertTrue(contact.uid in backend.circleMemberUids(circleId))
    }

    @Test
    fun listSearchNarrowsToTheMatchingSeededContact() {
        val targetGiven = uniqueName("Search")
        val targetSurname = "Match"
        val targetDisplay = "$targetGiven $targetSurname"
        val decoyGiven = uniqueName("Decoy")
        val decoySurname = "Other"
        val decoyDisplay = "$decoyGiven $decoySurname"
        createTestContact(targetGiven, targetSurname)
        createTestContact(decoyGiven, decoySurname)

        waitForText("Dashboard")
        navigateViaDrawer("Contacts")
        waitForText("Search contacts")

        // Both rows exist before filtering — otherwise the absent-row assertion
        // below would pass trivially.
        searchFor(decoyGiven)
        waitForText(decoyDisplay)
        searchFor(targetGiven)
        // Issue #4403: both conditions in one poll. [searchFor] clears the box before typing,
        // which reloads the unfiltered list (target and decoy), and the debounced search then
        // empties it (neither) before the filtered page arrives. Waiting for the target, then
        // for the decoy to go, passed on those two frames and found no target afterwards.
        compose.waitUntil(DEFAULT_SERVER_TIMEOUT_MS) {
            compose.onAllNodesWithText(targetDisplay).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText(decoyDisplay).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForReminder(message: String): JSONObject {
        var found: JSONObject? = null
        compose.waitUntil(DEFAULT_SERVER_TIMEOUT_MS) {
            found = backend.reminders(contact.id)
                .firstOrNull { it.optString("message") == message }
            found != null
        }
        return requireNotNull(found)
    }

    private companion object {
        const val DEFAULT_SERVER_TIMEOUT_MS = 30_000L
        const val REMINDER_MESSAGE = "Weekly check-in for the authoring-journey test"
    }
}
