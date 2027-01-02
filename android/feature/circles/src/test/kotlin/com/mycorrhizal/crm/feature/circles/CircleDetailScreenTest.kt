package com.mycorrhizal.crm.feature.circles

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.domain.repository.CircleDetail
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.CircleMember
import com.mycorrhizal.crm.model.network.CircleTimelinePage
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #682: the circle detail screen — member list, the resolved-name /
 * group-SMS actions, and the add-member dialog — had no test coverage.
 * Mounts the real screen against a [CircleDetailViewModel] backed by mocked
 * repositories.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CircleDetailScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val alice = ContactSummary(
        id = 42,
        uid = "uid-alice",
        firstname = "Alice",
        lastname = "Smith"
    )

    private fun stubEmptyTimeline(repository: CircleRepository) {
        coEvery { repository.getTimeline(any(), any()) } returns
            Result.success(CircleTimelinePage())
    }

    private fun str(@StringRes res: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(res, *args)

    private fun setScreen(
        members: List<CircleMember> = listOf(
            CircleMember(id = 1, circleId = "c1", memberVCardUid = "uid-alice")
        ),
        resolve: Map<String, ContactSummary> = emptyMap(),
        onNavigate: (Int) -> Unit = {},
        onShare: ((String) -> Unit)? = null,
        serverVersion: AppVersion? = null
    ) {
        val circleRepository = mockk<CircleRepository>().also(::stubEmptyTimeline)
        val contactRepository = mockk<ContactRepository>()
        coEvery { circleRepository.getWithMembers("c1") } returns Result.success(
            CircleDetail(circle = Circle(id = "c1", name = "Family"), members = members)
        )
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(resolve)
        val vm = CircleDetailViewModel(
            circleRepository,
            contactRepository,
            SavedStateHandle(mapOf("circleId" to "c1"))
        )
        composeTestRule.setContent {
            CompositionLocalProvider(LocalServerVersion provides serverVersion) {
                MycorrhizalTheme(darkTheme = false) {
                    CircleDetailScreen(
                        onBack = {},
                        onNavigateToContact = onNavigate,
                        onShareCircle = onShare,
                        viewModel = vm
                    )
                }
            }
        }
    }

    @Test
    fun `circle detail renders the circle name and its members`() {
        setScreen(resolve = mapOf("uid-alice" to alice))

        composeTestRule.onNodeWithText("Family").assertIsDisplayed()
        // Issue #1768: the contact's name, never the raw vCard UID.
        composeTestRule.onNodeWithText("Alice Smith").assertIsDisplayed()
        composeTestRule.onNodeWithText("uid-alice").assertDoesNotExist()
    }

    @Test
    fun `text everyone with fewer than two phone numbers stays tappable and says why`() {
        setScreen(resolve = mapOf("uid-alice" to alice))

        composeTestRule.onNodeWithContentDescription(str(R.string.circles_text_everyone))
            .assertIsEnabled().performClick()

        composeTestRule.onNodeWithText(
            "To text everyone, at least two members need a phone number."
        ).assertIsDisplayed()
    }

    @Test
    fun `a member missing from the cache shows Unknown contact never its UID`() {
        setScreen()

        composeTestRule.onNodeWithText(str(R.string.contact_unknown)).assertIsDisplayed()
        composeTestRule.onNodeWithText("uid-alice").assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription(
            str(R.string.circles_remove_member_named, str(R.string.contact_unknown))
        ).assertIsDisplayed()
    }

    @Test
    fun `tapping a resolved row opens the contact and an unresolved row is inert`() {
        var opened: Int? = null
        setScreen(
            members = listOf(
                CircleMember(id = 1, circleId = "c1", memberVCardUid = "uid-alice"),
                CircleMember(id = 2, circleId = "c1", memberVCardUid = "uid-ghost")
            ),
            resolve = mapOf("uid-alice" to alice),
            onNavigate = { opened = it }
        )

        composeTestRule.onNodeWithText(str(R.string.contact_unknown)).performClick()
        assertEquals(null, opened)
        composeTestRule.onNodeWithText("Alice Smith").performClick()
        assertEquals(42, opened)
    }

    @Test
    fun `resolved rows render with a thumbnail or a full photo`() {
        var opened: Int? = null
        setScreen(
            members = listOf(
                CircleMember(id = 1, circleId = "c1", memberVCardUid = "uid-alice"),
                CircleMember(id = 2, circleId = "c1", memberVCardUid = "uid-bob")
            ),
            resolve = mapOf(
                "uid-alice" to alice.copy(photoThumbnail = "/thumb-a.jpg"),
                "uid-bob" to ContactSummary(
                    id = 43,
                    uid = "uid-bob",
                    firstname = "Bob",
                    photo = "/photo-b.jpg"
                )
            ),
            onNavigate = { opened = it }
        )

        composeTestRule.onNodeWithText("Alice Smith").assertIsDisplayed()
        composeTestRule.onNodeWithText("Bob").performClick()
        assertEquals(43, opened)
    }

    @Test
    fun `a resolved contact without a numeric id is not tappable`() {
        var opened: Int? = null
        setScreen(resolve = mapOf("uid-alice" to alice.copy(id = 0)), onNavigate = { opened = it })

        composeTestRule.onNodeWithText("Alice Smith").performClick()
        assertEquals(null, opened)
    }

    @Test
    fun `the remove button announces the member name`() {
        setScreen(resolve = mapOf("uid-alice" to alice))

        composeTestRule.onNodeWithContentDescription(
            str(R.string.circles_remove_member_named, "Alice Smith")
        )
            .assertIsDisplayed()
    }

    @Test
    fun `circle detail has no accessibility violations`() {
        setScreen()

        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `an empty circle shows the empty state`() {
        setScreen(members = emptyList())

        composeTestRule.onNodeWithText(str(R.string.circles_members_empty)).assertIsDisplayed()
    }

    @Test
    fun `removing a member calls the repository`() {
        val circleRepository = mockk<CircleRepository>().also(::stubEmptyTimeline)
        val contactRepository = mockk<ContactRepository>()
        coEvery { circleRepository.getWithMembers("c1") } returns Result.success(
            CircleDetail(
                circle = Circle(id = "c1", name = "Family"),
                members = listOf(
                    CircleMember(id = 1, circleId = "c1", memberVCardUid = "uid-alice")
                )
            )
        )
        coEvery {
            contactRepository.resolveByUid(
                any()
            )
        } returns Result.success(mapOf("uid-alice" to alice))
        coEvery { circleRepository.removeMember("c1", "uid-alice") } returns Result.success(Unit)
        val vm = CircleDetailViewModel(
            circleRepository,
            contactRepository,
            SavedStateHandle(mapOf("circleId" to "c1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme { CircleDetailScreen(onBack = {}, viewModel = vm) }
        }

        composeTestRule.onNodeWithContentDescription(
            str(R.string.circles_remove_member_named, "Alice Smith")
        )
            .performClick()

        coVerify(exactly = 1) { circleRepository.removeMember("c1", "uid-alice") }
        composeTestRule.onNodeWithText("Alice Smith").assertDoesNotExist()
    }

    @Test
    fun `the add-member dialog confirms a typed uid`() {
        val circleRepository = mockk<CircleRepository>().also(::stubEmptyTimeline)
        val contactRepository = mockk<ContactRepository>()
        coEvery { circleRepository.getWithMembers("c1") } returns Result.success(
            CircleDetail(circle = Circle(id = "c1", name = "Family"), members = emptyList())
        )
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(emptyMap())
        coEvery { circleRepository.addMember("c1", "uid-new") } returns Result.success(
            CircleMember(id = 2, circleId = "c1", memberVCardUid = "uid-new")
        )
        val vm = CircleDetailViewModel(
            circleRepository,
            contactRepository,
            SavedStateHandle(mapOf("circleId" to "c1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme { CircleDetailScreen(onBack = {}, viewModel = vm) }
        }

        composeTestRule.onNodeWithContentDescription(
            str(R.string.circles_add_member)
        ).performClick()

        composeTestRule.onNodeWithText(str(R.string.action_add)).assertIsNotEnabled()
        composeTestRule.onNodeWithText(
            str(R.string.circles_member_vcard_uid)
        ).performTextInput("uid-new")
        composeTestRule.onNodeWithText(str(R.string.action_add)).assertIsEnabled().performClick()

        coVerify(exactly = 1) { circleRepository.addMember("c1", "uid-new") }
        composeTestRule.onNodeWithText(str(R.string.contact_unknown)).assertIsDisplayed()
    }

    @Test
    fun `an initial load renders the loading skeleton`() {
        val circleRepository = mockk<CircleRepository>().also(::stubEmptyTimeline)
        val contactRepository = mockk<ContactRepository>()
        val gate = CompletableDeferred<Result<CircleDetail>>()
        coEvery { circleRepository.getWithMembers("c1") } coAnswers { gate.await() }
        val vm = CircleDetailViewModel(
            circleRepository,
            contactRepository,
            SavedStateHandle(mapOf("circleId" to "c1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme { CircleDetailScreen(onBack = {}, viewModel = vm) }
        }

        composeTestRule.onNodeWithContentDescription(
            str(R.string.a11y_state_loading)
        ).assertIsDisplayed()
    }

    @Test
    fun `a failed load with no members renders the error text`() {
        val circleRepository = mockk<CircleRepository>().also(::stubEmptyTimeline)
        val contactRepository = mockk<ContactRepository>()
        coEvery { circleRepository.getWithMembers("c1") } returns
            Result.failure(ApiError.Client(500, "boom"))
        coEvery { contactRepository.resolveByUid(any()) } returns Result.success(emptyMap())
        val vm = CircleDetailViewModel(
            circleRepository,
            contactRepository,
            SavedStateHandle(mapOf("circleId" to "c1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme { CircleDetailScreen(onBack = {}, viewModel = vm) }
        }

        // The error is both the body Text and the transient snackbar, so assert
        // on the collection rather than a single node.
        assertTrue(composeTestRule.onAllNodesWithText("boom").fetchSemanticsNodes().isNotEmpty())
    }

    // Issue #2629: a failed load is the shared ErrorState (localized reason text) with a Retry
    // that re-runs the load; the transient snackbar must not also announce it.
    @Test
    fun `a failed load shows the localized reason with Retry that reloads the members`() {
        val circleRepository = mockk<CircleRepository>().also(::stubEmptyTimeline)
        val contactRepository = mockk<ContactRepository>()
        coEvery { circleRepository.getWithMembers("c1") } returnsMany listOf(
            Result.failure(
                ApiError.Client(
                    409,
                    "raw-body-not-shown",
                    ErrorReason(ErrorReasonCode.FEED_LIMIT_REACHED, mapOf("max" to 50.0))
                )
            ),
            Result.success(
                CircleDetail(
                    circle = Circle(id = "c1", name = "Family"),
                    members = listOf(
                        CircleMember(id = 1, circleId = "c1", memberVCardUid = "uid-alice")
                    )
                )
            )
        )
        coEvery { contactRepository.resolveByUid(any()) } returns
            Result.success(mapOf("uid-alice" to alice))
        val vm = CircleDetailViewModel(
            circleRepository,
            contactRepository,
            SavedStateHandle(mapOf("circleId" to "c1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme { CircleDetailScreen(onBack = {}, viewModel = vm) }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("feed limit reached (maximum 50 active feeds)")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("raw-body-not-shown").assertDoesNotExist()
        composeTestRule.onNodeWithText(str(R.string.circles_members_empty)).assertDoesNotExist()

        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Alice Smith").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
        coVerify(exactly = 2) { circleRepository.getWithMembers("c1") }
    }

    // The ErrorState is not a toast: a mutation error while it is on screen still toasts, and the
    // ErrorState (with its Retry) stays.
    @Test
    fun `a mutation error still toasts while the load error stays on screen`() {
        val circleRepository = mockk<CircleRepository>().also(::stubEmptyTimeline)
        val contactRepository = mockk<ContactRepository>()
        coEvery { circleRepository.getWithMembers("c1") } returns
            Result.failure(ApiError.Client(500, "down"))
        coEvery { circleRepository.addMember("c1", "uid-x") } returns
            Result.failure(ApiError.Client(400, "cannot-add"))
        val vm = CircleDetailViewModel(
            circleRepository,
            contactRepository,
            SavedStateHandle(mapOf("circleId" to "c1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme { CircleDetailScreen(onBack = {}, viewModel = vm) }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("down").assertIsDisplayed()

        composeTestRule.runOnIdle { vm.addMember("uid-x") }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("cannot-add").assertIsDisplayed()
        composeTestRule.onNodeWithText("down").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertIsDisplayed()
    }

    // Issue #2629: a failed refresh with members already on screen is not a full-screen error:
    // the list stays and the failure is announced by the transient message.
    @Test
    fun `a failed refresh keeps the members and toasts the error`() {
        val circleRepository = mockk<CircleRepository>().also(::stubEmptyTimeline)
        val contactRepository = mockk<ContactRepository>()
        coEvery { circleRepository.getWithMembers("c1") } returnsMany listOf(
            Result.success(
                CircleDetail(
                    circle = Circle(id = "c1", name = "Family"),
                    members = listOf(
                        CircleMember(id = 1, circleId = "c1", memberVCardUid = "uid-alice")
                    )
                )
            ),
            Result.failure(ApiError.Client(500, "down"))
        )
        coEvery { contactRepository.resolveByUid(any()) } returns
            Result.success(mapOf("uid-alice" to alice))
        val vm = CircleDetailViewModel(
            circleRepository,
            contactRepository,
            SavedStateHandle(mapOf("circleId" to "c1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme { CircleDetailScreen(onBack = {}, viewModel = vm) }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Alice Smith").assertIsDisplayed()

        composeTestRule.runOnIdle { vm.load() }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("down").assertIsDisplayed()
        composeTestRule.onNodeWithText("Alice Smith").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
    }

    // A missing circle id is not a network failure: plain message, no Retry to offer.
    @Test
    fun `a missing circle id shows its message without Retry`() {
        val circleRepository = mockk<CircleRepository>().also(::stubEmptyTimeline)
        val contactRepository = mockk<ContactRepository>()
        val vm = CircleDetailViewModel(circleRepository, contactRepository, SavedStateHandle())
        composeTestRule.setContent {
            MycorrhizalTheme { CircleDetailScreen(onBack = {}, viewModel = vm) }
        }
        composeTestRule.waitForIdle()

        assertTrue(
            composeTestRule.onAllNodesWithText(str(R.string.circles_error_missing_id))
                .fetchSemanticsNodes().isNotEmpty()
        )
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
    }

    // Issue #2518: a circle can be shared as a standing grant, keyed by its id.
    @Test
    fun `the share action hands the circle id to the callback`() {
        var shared: String? = null
        setScreen(onShare = { shared = it })

        composeTestRule.onNodeWithContentDescription(str(R.string.shares_standing_title_circle))
            .assertIsDisplayed()
            .performClick()

        assertEquals("c1", shared)
    }

    @Test
    fun `no share callback means no share action`() {
        setScreen()
        composeTestRule.onNodeWithContentDescription(str(R.string.shares_standing_title_circle))
            .assertDoesNotExist()
    }

    // Issue #2527: share grants shipped after v1.6.0 (floor v1.7.0).
    @Test
    fun `a v1_6_0 server hides the share action`() {
        setScreen(onShare = {}, serverVersion = AppVersion(1, 6, 0))
        composeTestRule.onNodeWithContentDescription(str(R.string.shares_standing_title_circle))
            .assertDoesNotExist()
    }

    @Test
    fun `a v1_7_0 server shows the share action`() {
        setScreen(onShare = {}, serverVersion = AppVersion(1, 7, 0))
        composeTestRule.onNodeWithContentDescription(str(R.string.shares_standing_title_circle))
            .assertIsDisplayed()
    }

    // Issue #4603: a failed timeline load is announced.
    @Test
    fun `a timeline failure is an assertive live region`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                androidx.compose.foundation.lazy.LazyColumn {
                    circleTimelineSection(
                        state = CircleDetailUiState(
                            timelineError = ApiError.Client(400, "timeline boom")
                        ),
                        onNavigateToContact = {},
                        onLoadMore = {},
                        onRetry = {}
                    )
                }
            }
        }
        composeTestRule.onNodeWithText("timeline boom").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive)
        )
    }
}
