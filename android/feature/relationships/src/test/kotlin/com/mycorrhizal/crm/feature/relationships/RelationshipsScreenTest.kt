package com.mycorrhizal.crm.feature.relationships

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.RelationshipEdgeRepository
import com.mycorrhizal.crm.model.network.Card
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.RelationshipEdge
import com.mycorrhizal.crm.model.network.RelationshipEdgeStatuses
import com.mycorrhizal.crm.model.network.RelationshipEdgeTypes
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #682: the relationships screen — confirmed + suggested edge rows, the
 * accept/delete/reject flows, and the create dialog — had no test coverage
 * (the module also lacked the `:core:testing` a11y helpers). Mounts the real
 * screen against a [RelationshipsViewModel] backed by mocked repositories.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RelationshipsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun str(@StringRes res: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(res, *args)

    private fun setScreen(
        edges: List<RelationshipEdge> = emptyList(),
        resolve: Map<String, ContactSummary> = emptyMap(),
        onNavigateToContact: (Int) -> Unit = {}
    ) {
        val edgeRepository = mockk<RelationshipEdgeRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { contactRepository.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(uid = "u-viewed"))
        )
        coEvery {
            edgeRepository.listForContact(
                "u-viewed",
                null,
                null
            )
        } returns Result.success(edges)
        if (resolve.isNotEmpty()) {
            coEvery { contactRepository.resolveByUid(any()) } returns Result.success(resolve)
        }
        val vm = RelationshipsViewModel(
            edgeRepository,
            contactRepository,
            SavedStateHandle(mapOf("contactId" to 5))
        )
        composeTestRule.setContent {
            MycorrhizalTheme(darkTheme = false) {
                RelationshipsScreen(
                    onBack = {},
                    onNavigateToContact = onNavigateToContact,
                    viewModel = vm
                )
            }
        }
    }

    private fun confirmedEdge(id: String, source: String, target: String, type: String) =
        RelationshipEdge(
            id = id,
            sourceId = source,
            targetId = target,
            type = type,
            status = RelationshipEdgeStatuses.CONFIRMED
        )

    @Test
    fun `renders confirmed edges with the other party's resolved name`() {
        setScreen(
            edges = listOf(
                confirmedEdge("e1", "u-other", "u-viewed", RelationshipEdgeTypes.FRIEND_OF)
            ),
            resolve = mapOf(
                "u-other" to ContactSummary(id = 9, uid = "u-other", firstname = "Alice")
            )
        )

        composeTestRule.onNodeWithText("Alice").assertIsDisplayed()
        composeTestRule.onNodeWithText("Friend").assertIsDisplayed()
    }

    @Test
    fun `an asymmetric edge reads as the other party's role from either direction`() {
        // parent_of stored as source=viewed -> target=other means "viewed is other's parent",
        // so the OTHER party is the viewed contact's child; and the reverse.
        setScreen(
            edges = listOf(
                confirmedEdge("e1", "u-viewed", "u-kid", RelationshipEdgeTypes.PARENT_OF),
                confirmedEdge("e2", "u-mom", "u-viewed", RelationshipEdgeTypes.PARENT_OF)
            ),
            resolve = mapOf(
                "u-kid" to ContactSummary(id = 9, uid = "u-kid", firstname = "Kid"),
                "u-mom" to ContactSummary(id = 10, uid = "u-mom", firstname = "Mom")
            )
        )

        composeTestRule.onNodeWithText("Child").assertIsDisplayed()
        composeTestRule.onNodeWithText("Parent").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("parent of").assertCountEquals(0)
    }

    @Test
    fun `an unknown relationship token is humanized not shown raw`() {
        setScreen(
            edges = listOf(confirmedEdge("e1", "u-other", "u-viewed", "godparent_of")),
            resolve = mapOf(
                "u-other" to ContactSummary(id = 9, uid = "u-other", firstname = "Alice")
            )
        )

        // Unregistered tokens collapse to related_to in effectiveType; either way never raw.
        composeTestRule.onAllNodesWithText("godparent_of").assertCountEquals(0)
        composeTestRule.onNodeWithText("Related to").assertIsDisplayed()
    }

    @Test
    fun `renders the suggested section with accept and reject actions`() {
        setScreen(
            edges = listOf(
                confirmedEdge("e1", "u-other", "u-viewed", RelationshipEdgeTypes.FRIEND_OF),
                RelationshipEdge(
                    id = "e2",
                    sourceId = "u-viewed",
                    targetId = "u-bob",
                    type = RelationshipEdgeTypes.SPOUSE_OF,
                    status = RelationshipEdgeStatuses.SUGGESTED
                )
            ),
            resolve = mapOf(
                "u-other" to ContactSummary(id = 9, uid = "u-other", firstname = "Alice"),
                "u-bob" to ContactSummary(id = 10, uid = "u-bob", firstname = "Bob")
            )
        )

        // The suggested section header and the suggested-row status label both
        // read "Suggested" — two nodes; the point is both appear.
        composeTestRule.onAllNodesWithText(str(R.string.relationships_suggested_section))
            .assertCountEquals(2)
        composeTestRule.onNodeWithText("Bob").assertIsDisplayed()
        composeTestRule.onNodeWithText(str(R.string.relationships_accept))
            .assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Reject Bob").assertIsDisplayed()
    }

    @Test
    fun `an empty relationship list shows the empty state`() {
        setScreen()

        composeTestRule.onNodeWithText(str(R.string.relationships_empty))
            .assertIsDisplayed()
    }

    @Test
    fun `relationships screen has no accessibility violations`() {
        setScreen(
            edges = listOf(
                confirmedEdge("e1", "u-other", "u-viewed", RelationshipEdgeTypes.FRIEND_OF)
            ),
            resolve = mapOf(
                "u-other" to ContactSummary(id = 9, uid = "u-other", firstname = "Alice")
            )
        )

        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `deleting a confirmed edge confirms then calls the repository`() {
        val edgeRepository = mockk<RelationshipEdgeRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { contactRepository.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(uid = "u-viewed"))
        )
        coEvery { edgeRepository.listForContact("u-viewed", null, null) } returns Result.success(
            listOf(confirmedEdge("e1", "u-other", "u-viewed", RelationshipEdgeTypes.FRIEND_OF))
        )
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(
            mapOf("u-other" to ContactSummary(id = 9, uid = "u-other", firstname = "Alice"))
        )
        coEvery { edgeRepository.delete("e1") } returns Result.success(Unit)
        val vm = RelationshipsViewModel(
            edgeRepository,
            contactRepository,
            SavedStateHandle(mapOf("contactId" to 5))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                RelationshipsScreen(
                    onBack = {},
                    onNavigateToContact = {},
                    viewModel = vm
                )
            }
        }

        composeTestRule.onNodeWithContentDescription("Delete Alice").performClick()
        composeTestRule.onNodeWithText(str(R.string.relationships_delete_title))
            .assertIsDisplayed()
        composeTestRule.onNodeWithText(str(R.string.action_delete)).performClick()

        coVerify(exactly = 1) { edgeRepository.delete("e1") }
    }

    @Test
    fun `the fab opens the create relationship form`() {
        setScreen()

        composeTestRule.onNodeWithContentDescription(
            str(R.string.relationships_new)
        ).performClick()

        // Issue #1773: a full-screen form replaced the list (and its FAB).
        composeTestRule.onNodeWithTag("relationship-type").assertIsDisplayed()
    }

    @Test
    fun `the empty state offers the create action and opens the form`() {
        setScreen()

        composeTestRule.onNodeWithText(str(R.string.relationships_empty)).assertIsDisplayed()
        composeTestRule.onNodeWithText(str(R.string.relationships_empty_body)).assertIsDisplayed()
        composeTestRule.onNodeWithText(str(R.string.relationships_new)).performClick()

        composeTestRule.onNodeWithTag("relationship-type").assertIsDisplayed()
    }

    @Test
    fun `a failed edge load renders the inline error message`() {
        val edgeRepository = mockk<RelationshipEdgeRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { contactRepository.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(uid = "u-viewed"))
        )
        coEvery { edgeRepository.listForContact("u-viewed", null, null) } returns Result.failure(
            ApiError.Client(500, "boom")
        )
        val vm = RelationshipsViewModel(
            edgeRepository,
            contactRepository,
            SavedStateHandle(mapOf("contactId" to 5))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                RelationshipsScreen(
                    onBack = {},
                    onNavigateToContact = {},
                    viewModel = vm
                )
            }
        }
        composeTestRule.waitForIdle()

        assertTrue(
            composeTestRule.onAllNodesWithText("boom").fetchSemanticsNodes().isNotEmpty()
        )
    }

    // Issue #2629: a failed edge load is the shared ErrorState (localized reason) with a Retry
    // that re-runs the load; the transient snackbar must not also announce it.
    @Test
    fun `a failed edge load shows the localized reason with Retry that reloads the edges`() {
        val edgeRepository = mockk<RelationshipEdgeRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { contactRepository.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(uid = "u-viewed"))
        )
        coEvery { edgeRepository.listForContact("u-viewed", null, null) } returnsMany listOf(
            Result.failure(
                ApiError.Client(
                    409,
                    "raw-body-not-shown",
                    ErrorReason(ErrorReasonCode.FEED_LIMIT_REACHED, mapOf("max" to 50.0))
                )
            ),
            Result.success(
                listOf(confirmedEdge("e1", "u-other", "u-viewed", RelationshipEdgeTypes.FRIEND_OF))
            )
        )
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(
            mapOf("u-other" to ContactSummary(id = 9, uid = "u-other", firstname = "Alice"))
        )
        val vm = RelationshipsViewModel(
            edgeRepository,
            contactRepository,
            SavedStateHandle(mapOf("contactId" to 5))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                RelationshipsScreen(onBack = {}, onNavigateToContact = {}, viewModel = vm)
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("feed limit reached (maximum 50 active feeds)")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("raw-body-not-shown").assertDoesNotExist()
        composeTestRule.onNodeWithText(str(R.string.relationships_empty)).assertDoesNotExist()

        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithContentDescription("Delete Alice").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
        coVerify(exactly = 2) { edgeRepository.listForContact("u-viewed", null, null) }
    }

    // A failed CONTACT fetch (not a missing UID) is the same ErrorState: the real localized reason
    // with a Retry that re-runs the whole load, never the "no VCard UID" message.
    @Test
    fun `a failed contact fetch shows the localized reason with Retry and not the no-uid message`() {
        val edgeRepository = mockk<RelationshipEdgeRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { contactRepository.getContact(5) } returnsMany listOf(
            Result.failure(
                ApiError.Client(
                    409,
                    "raw-body-not-shown",
                    ErrorReason(ErrorReasonCode.FEED_LIMIT_REACHED, mapOf("max" to 50.0))
                )
            ),
            Result.success(ContactRecordResponse(id = 5, card = Card(uid = "u-viewed")))
        )
        coEvery { edgeRepository.listForContact("u-viewed", null, null) } returns
            Result.success(emptyList())
        val vm = RelationshipsViewModel(
            edgeRepository,
            contactRepository,
            SavedStateHandle(mapOf("contactId" to 5))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                RelationshipsScreen(onBack = {}, onNavigateToContact = {}, viewModel = vm)
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("feed limit reached (maximum 50 active feeds)")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("raw-body-not-shown").assertDoesNotExist()
        composeTestRule.onNodeWithText(str(R.string.relationships_error_no_vcard_uid))
            .assertDoesNotExist()

        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
        coVerify(exactly = 2) { contactRepository.getContact(5) }
    }

    // The ErrorState is not a toast: a mutation error while it is on screen still toasts, and the
    // ErrorState (with its Retry) stays.
    @Test
    fun `a mutation error still toasts while the load error stays on screen`() {
        val edgeRepository = mockk<RelationshipEdgeRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { contactRepository.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(uid = "u-viewed"))
        )
        coEvery { edgeRepository.listForContact("u-viewed", null, null) } returns
            Result.failure(ApiError.Client(500, "down"))
        coEvery { edgeRepository.delete("e1") } returns
            Result.failure(ApiError.Client(400, "cannot-delete"))
        val vm = RelationshipsViewModel(
            edgeRepository,
            contactRepository,
            SavedStateHandle(mapOf("contactId" to 5))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                RelationshipsScreen(onBack = {}, onNavigateToContact = {}, viewModel = vm)
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("down").assertIsDisplayed()

        composeTestRule.runOnIdle { vm.delete("e1") }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("cannot-delete").assertIsDisplayed()
        composeTestRule.onNodeWithText("down").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertIsDisplayed()
    }

    // Issue #2629: a failed refresh with edges already listed keeps the list and toasts.
    @Test
    fun `a failed refresh keeps the edges and toasts the error`() {
        val edgeRepository = mockk<RelationshipEdgeRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { contactRepository.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(uid = "u-viewed"))
        )
        coEvery { edgeRepository.listForContact("u-viewed", null, null) } returnsMany listOf(
            Result.success(
                listOf(confirmedEdge("e1", "u-other", "u-viewed", RelationshipEdgeTypes.FRIEND_OF))
            ),
            Result.failure(ApiError.Client(500, "down"))
        )
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(
            mapOf("u-other" to ContactSummary(id = 9, uid = "u-other", firstname = "Alice"))
        )
        val vm = RelationshipsViewModel(
            edgeRepository,
            contactRepository,
            SavedStateHandle(mapOf("contactId" to 5))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                RelationshipsScreen(onBack = {}, onNavigateToContact = {}, viewModel = vm)
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Alice", substring = true).assertIsDisplayed()

        composeTestRule.runOnIdle { vm.load() }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("down").assertIsDisplayed()
        composeTestRule.onNodeWithText("Alice", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
    }

    // A missing contact id is not a network failure: plain message, no Retry to offer.
    @Test
    fun `a missing contact id shows its message without Retry`() {
        val vm = RelationshipsViewModel(
            mockk<RelationshipEdgeRepository>(),
            mockk<ContactRepository>(),
            SavedStateHandle()
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                RelationshipsScreen(onBack = {}, onNavigateToContact = {}, viewModel = vm)
            }
        }
        composeTestRule.waitForIdle()

        assertTrue(
            composeTestRule.onAllNodesWithText(str(R.string.relationships_error_missing_contact_id))
                .fetchSemanticsNodes().isNotEmpty()
        )
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
    }

    @Test
    fun `a suggested section with no confirmed edges renders without the separator`() {
        // The divider is only composed when a confirmed edge precedes the
        // suggested section; with suggested-only edges the alternative
        // (empty) branch of that guard runs.
        setScreen(
            edges = listOf(
                RelationshipEdge(
                    id = "e2",
                    sourceId = "u-viewed",
                    targetId = "u-bob",
                    type = RelationshipEdgeTypes.SPOUSE_OF,
                    status = RelationshipEdgeStatuses.SUGGESTED
                )
            ),
            resolve = mapOf(
                "u-bob" to ContactSummary(id = 10, uid = "u-bob", firstname = "Bob")
            )
        )
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Bob").assertIsDisplayed()
        composeTestRule.onAllNodesWithText(str(R.string.relationships_suggested_section))
            .assertCountEquals(2)
        composeTestRule.onNodeWithText(str(R.string.relationships_accept)).assertIsDisplayed()
    }

    // Issue #4603: the inline load error is announced.
    @Test
    fun `the inline no-UID error is an assertive live region`() {
        val edgeRepository = mockk<RelationshipEdgeRepository>()
        val contactRepository = mockk<ContactRepository>()
        coEvery { contactRepository.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card())
        )
        val vm = RelationshipsViewModel(
            edgeRepository,
            contactRepository,
            SavedStateHandle(mapOf("contactId" to 5))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                RelationshipsScreen(onBack = {}, onNavigateToContact = {}, viewModel = vm)
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodes(
            hasText(str(R.string.relationships_error_no_vcard_uid)) and
                SemanticsMatcher.expectValue(
                    SemanticsProperties.LiveRegion,
                    LiveRegionMode.Assertive
                )
        ).onFirst().assertExists()
    }
}
