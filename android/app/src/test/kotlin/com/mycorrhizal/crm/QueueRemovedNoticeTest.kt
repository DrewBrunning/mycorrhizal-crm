package com.mycorrhizal.crm

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.data.queue.QueueRemovedNotice
import com.mycorrhizal.crm.data.queue.QueueRemovedNoticeStore
import com.mycorrhizal.crm.data.session.QueueOwner
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.time.Instant
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** ADR 0052, issue #4321: "Unsent items were removed". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QueueRemovedNoticeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var originalTimeZone: TimeZone
    private lateinit var originalLocale: Locale

    @Before
    fun pinTimeZoneAndLocale() {
        originalTimeZone = TimeZone.getDefault()
        originalLocale = Locale.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        Locale.setDefault(Locale.US)
    }

    @After
    fun restoreTimeZoneAndLocale() {
        TimeZone.setDefault(originalTimeZone)
        Locale.setDefault(originalLocale)
    }

    private val removedAt = Instant.parse("2026-03-04T12:00:00Z").toEpochMilli()

    private val stored = MutableStateFlow(
        listOf(
            QueueRemovedNotice("p1:2", 9, removedAt),
            QueueRemovedNotice("p1:1", 3, removedAt)
        )
    )
    private val store = object : QueueRemovedNoticeStore {
        override val notices: Flow<List<QueueRemovedNotice>> = stored
        override suspend fun save(notice: QueueRemovedNotice) = Unit
        override suspend fun delete(ownerKey: String) =
            stored.update { list -> list.filterNot { it.ownerKey == ownerKey } }

        override suspend fun deleteProfile(profileId: String) = Unit
    }

    private var owner: QueueOwner? = QueueOwner("p1:1", "https://a.example", null)
    private val session = mockk<SessionManager> {
        every { observeSession() } returns MutableStateFlow(SessionState(isLoggedIn = true))
        every { observeActiveProfile() } returns MutableStateFlow<ServerProfile?>(null)
        coEvery { queueOwner() } answers { owner }
    }

    private fun show() {
        val viewModel = QueueRemovedNoticeViewModel(session, store)
        composeTestRule.setContent {
            MycorrhizalTheme { QueueRemovedNoticePrompt(DateFormat.US, viewModel) }
        }
    }

    @Test
    fun `the owner is told the count and the date, once`() {
        show()

        composeTestRule.onNodeWithText("Unsent items were removed").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Another account signed in on this phone on 03/04/2026, so 3 items that were " +
                "not sent were deleted. They cannot be recovered."
        ).assertIsDisplayed()

        composeTestRule.onNodeWithTag("queue-removed-ok").performClick()

        composeTestRule.onNodeWithText("Unsent items were removed").assertDoesNotExist()
        assertEquals(listOf("p1:2"), stored.value.map { it.ownerKey })
    }

    @Test
    fun `one item is worded in the singular`() {
        stored.value = listOf(QueueRemovedNotice("p1:1", 1, removedAt))

        show()

        composeTestRule.onNodeWithText(
            "Another account signed in on this phone on 03/04/2026, so 1 item that was " +
                "not sent was deleted. It cannot be recovered."
        ).assertIsDisplayed()
    }

    @Test
    fun `nobody else is shown the notice`() {
        owner = null

        show()

        composeTestRule.onNodeWithText("Unsent items were removed").assertDoesNotExist()
        assertEquals(2, stored.value.size)
    }
}
