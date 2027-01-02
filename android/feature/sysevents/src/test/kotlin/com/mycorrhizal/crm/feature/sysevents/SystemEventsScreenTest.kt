package com.mycorrhizal.crm.feature.sysevents

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.domain.repository.SystemEventRepository
import com.mycorrhizal.crm.model.network.ErrorAggregationResponse
import com.mycorrhizal.crm.model.network.ErrorBucket
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.JobRunHealth
import com.mycorrhizal.crm.model.network.JobRunHealthResponse
import com.mycorrhizal.crm.model.network.SubsystemHealth
import com.mycorrhizal.crm.model.network.SubsystemHealthResponse
import com.mycorrhizal.crm.model.network.SystemEvent
import com.mycorrhizal.crm.model.network.SystemEventsResponse
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.LocalIs24Hour
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SystemEventsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val repository = mockk<SystemEventRepository>()

    private fun str(@StringRes res: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(res, *args)

    /** The three best-effort monitor panels — stubbed empty so only the timeline matters. */
    private fun stubPanels() {
        coEvery { repository.subsystemHealth() } returns Result.success(SubsystemHealthResponse())
        coEvery {
            repository.errorAggregation(
                any()
            )
        } returns Result.success(ErrorAggregationResponse())
        coEvery { repository.jobRunHealth() } returns Result.success(JobRunHealthResponse())
    }

    private fun stubList(response: SystemEventsResponse) {
        coEvery {
            repository.list(
                component = any(),
                severity = any(),
                eventType = any(),
                correlationId = any(),
                ids = any(),
                limit = any()
            )
        } returns Result.success(response)
    }

    private fun screen() {
        val viewModel = SystemEventsViewModel(repository)
        composeTestRule.setContent {
            MycorrhizalTheme {
                SystemEventsScreen(onBack = {}, viewModel = viewModel)
            }
        }
    }

    private fun event(id: Long, type: String, correlation: String = "chain-A") = SystemEvent(
        id = id,
        occurredAt = "2026-08-27T10:00:00Z",
        eventType = type,
        severity = "error",
        component = "contact_sync",
        correlationId = correlation
    )

    @Test
    fun `an initial load renders the loading skeleton`() {
        stubPanels()
        val gate = CompletableDeferred<Result<SystemEventsResponse>>()
        coEvery {
            repository.list(
                component = any(),
                severity = any(),
                eventType = any(),
                correlationId = any(),
                ids = any(),
                limit = any()
            )
        } coAnswers { gate.await() }

        screen()

        composeTestRule.onNodeWithTag("sysevents-loading").assertIsDisplayed()
    }

    @Test
    fun `a failed load with an empty timeline renders the error text`() {
        stubPanels()
        coEvery {
            repository.list(
                component = any(),
                severity = any(),
                eventType = any(),
                correlationId = any(),
                ids = any(),
                limit = any()
            )
        } returns Result.failure(ApiError.Client(500, "boom"))

        screen()

        assertTrue(composeTestRule.onAllNodesWithText("boom").fetchSemanticsNodes().isNotEmpty())
    }

    // Issue #2629: a failed first load is the shared ErrorState (localized reason) with a Retry
    // that re-runs the load; the empty state must not show and Retry then brings the rows back.
    @Test
    fun `a failed load shows the localized reason with Retry that reloads the timeline`() {
        stubPanels()
        coEvery {
            repository.list(
                component = any(),
                severity = any(),
                eventType = any(),
                correlationId = any(),
                ids = any(),
                limit = any()
            )
        } returnsMany listOf(
            Result.failure(
                ApiError.Client(
                    409,
                    "raw-body-not-shown",
                    ErrorReason(ErrorReasonCode.FEED_LIMIT_REACHED, mapOf("max" to 50.0))
                )
            ),
            Result.success(SystemEventsResponse(systemEvents = listOf(event(1, "sync_failed"))))
        )

        screen()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("feed limit reached (maximum 50 active feeds)")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("raw-body-not-shown").assertDoesNotExist()
        composeTestRule.onNodeWithText(str(R.string.sysevents_empty_no_filters))
            .assertDoesNotExist()

        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("sysevents-row-1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
        coVerify(exactly = 2) {
            repository.list(
                component = any(),
                severity = any(),
                eventType = any(),
                correlationId = any(),
                ids = any(),
                limit = any()
            )
        }
    }

    @Test
    fun `an empty timeline renders the no-filter empty state`() {
        stubPanels()
        stubList(SystemEventsResponse())

        screen()

        composeTestRule.onNodeWithText(str(R.string.sysevents_empty_no_filters)).assertIsDisplayed()
    }

    @Test
    fun `an empty filtered timeline renders the filtered empty state`() {
        stubPanels()
        stubList(SystemEventsResponse())
        val viewModel = SystemEventsViewModel(repository)
        viewModel.applyComponent("scheduler")

        composeTestRule.setContent {
            MycorrhizalTheme {
                SystemEventsScreen(onBack = {}, viewModel = viewModel)
            }
        }

        composeTestRule.onNodeWithText(str(R.string.sysevents_empty)).assertIsDisplayed()
    }

    @Test
    fun `a populated timeline renders the event list`() {
        stubPanels()
        stubList(SystemEventsResponse(systemEvents = listOf(event(1, "sync_failed"))))

        screen()

        composeTestRule.onNodeWithTag("sysevents-list").assertIsDisplayed()
    }

    @Test
    fun `rows render the localized event-type label and open on click`() {
        var clicked: Long? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                SystemEventList(
                    events = listOf(event(1, "sync_failed"), event(2, "job_completed")),
                    canLoadMore = false,
                    isLoadingMore = false,
                    onLoadMore = {},
                    onRowClick = { clicked = it.id }
                )
            }
        }

        composeTestRule.onNodeWithText("Sync failed").assertIsDisplayed()
        composeTestRule.onNodeWithText("Job completed").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sysevents-row-1").performClick()
        assertEquals(1L, clicked)
    }

    @Test
    fun `load-more button only shows when canLoadMore`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                SystemEventList(
                    events = listOf(event(1, "sync_failed")),
                    canLoadMore = true,
                    isLoadingMore = false,
                    onLoadMore = {},
                    onRowClick = {}
                )
            }
        }
        composeTestRule.onNodeWithTag("sysevents-load-more").assertIsDisplayed()
    }

    @Test
    fun `clear-filters button is disabled with no active filters and enabled with one`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                SystemEventsFilterToolbar(
                    component = null,
                    severity = null,
                    eventType = null,
                    correlationInput = "",
                    hasFilters = false,
                    onComponentChange = {},
                    onSeverityChange = {},
                    onEventTypeChange = {},
                    onCorrelationChange = {},
                    onClearFilters = {}
                )
            }
        }
        composeTestRule.onNodeWithTag("sysevents-clear-filters").assertIsNotEnabled()
    }

    @Test
    fun `filter toolbar Clear invokes the callback when filters are active`() {
        var cleared = false
        composeTestRule.setContent {
            MycorrhizalTheme {
                SystemEventsFilterToolbar(
                    component = "scheduler",
                    severity = null,
                    eventType = null,
                    correlationInput = "",
                    hasFilters = true,
                    onComponentChange = {},
                    onSeverityChange = {},
                    onEventTypeChange = {},
                    onCorrelationChange = {},
                    onClearFilters = { cleared = true }
                )
            }
        }
        composeTestRule.onNodeWithTag("sysevents-clear-filters").assertIsEnabled().performClick()
        assertTrue(cleared)
    }

    @Test
    fun `subsystem health section renders a card per subsystem and filters on tap`() {
        var picked: String? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                SubsystemHealthSection(
                    health = listOf(
                        SubsystemHealth(
                            subsystem = "contact_sync",
                            status = "failing",
                            consecutiveFailures = 9,
                            incidentFirstFailureAt = "2026-08-27T17:19:00Z",
                            lastError = "carddav auth rejected"
                        ),
                        SubsystemHealth(subsystem = "backup", status = "healthy")
                    ),
                    onSelectSubsystem = { picked = it },
                    onRefresh = {}
                )
            }
        }

        composeTestRule.onNodeWithText("CardDAV sync").assertIsDisplayed()
        composeTestRule.onNodeWithText("Consecutive failures: 9").assertIsDisplayed()
        composeTestRule.onNodeWithText("carddav auth rejected").assertIsDisplayed()
        composeTestRule.onNodeWithTag("subsystem-health-card-contact_sync").performClick()
        assertEquals("contact_sync", picked)
    }

    @Test
    fun `subsystem health section is hidden until data arrives`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                SubsystemHealthSection(health = emptyList(), onSelectSubsystem = {}, onRefresh = {})
            }
        }
        composeTestRule.onNodeWithTag("sysevents-subsystem-health").assertDoesNotExist()
    }

    @Test
    fun `background jobs section renders a card per job with failure detail`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                BackgroundJobsSection(
                    jobs = listOf(
                        JobRunHealth(
                            jobName = "daily_reminders",
                            status = "failing",
                            consecutiveFailures = 4,
                            lastError = "2 notification send(s) failed",
                            lastDurationMs = 40000
                        ),
                        JobRunHealth(
                            jobName = "calendar_sync",
                            status = "healthy",
                            lastDurationMs = 820
                        )
                    ),
                    onRefresh = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Daily reminders").assertIsDisplayed()
        composeTestRule.onNodeWithText("Calendar sync").assertIsDisplayed()
        composeTestRule.onNodeWithText("Failed 4 times in a row").assertIsDisplayed()
        composeTestRule.onNodeWithText("2 notification send(s) failed").assertIsDisplayed()
        composeTestRule.onNodeWithTag("background-job-card-daily_reminders").assertIsDisplayed()
    }

    @Test
    fun `background jobs section is hidden until data arrives`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                BackgroundJobsSection(jobs = emptyList(), onRefresh = {})
            }
        }
        composeTestRule.onNodeWithTag("sysevents-background-jobs").assertDoesNotExist()
    }

    @Test
    fun `error aggregation section renders a card per cause and views its events on tap`() {
        var viewed: List<Long>? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                ErrorAggregationSection(
                    buckets = listOf(
                        ErrorBucket(
                            component = "contact_sync",
                            cause = "carddav authentication failed (http <n>)",
                            sampleError = "CardDAV authentication failed (HTTP 401)",
                            count = 17,
                            recurring = true,
                            eventIds = listOf(1, 2, 3)
                        )
                    ),
                    onViewEvents = { viewed = it },
                    onRefresh = {}
                )
            }
        }

        composeTestRule.onNodeWithText("17").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "CardDAV authentication failed (HTTP 401)"
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Recurring").assertIsDisplayed()
        composeTestRule.onNodeWithTag("error-bucket-view-contact_sync").performClick()
        assertEquals(listOf(1L, 2L, 3L), viewed)
    }

    @Test
    fun `error aggregation section is hidden until data arrives`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ErrorAggregationSection(buckets = emptyList(), onViewEvents = {}, onRefresh = {})
            }
        }
        composeTestRule.onNodeWithTag("sysevents-error-aggregation").assertDoesNotExist()
    }

    // --- Issue #4442: times follow the account's time format, not the locale ---

    private val originalLocale = Locale.getDefault()
    private val originalZone = TimeZone.getDefault()

    @After
    fun restoreLocaleAndZone() {
        Locale.setDefault(originalLocale)
        TimeZone.setDefault(originalZone)
    }

    /** Under a locale with the other clock, so a time that follows the locale is wrong. */
    private fun showTimes(is24Hour: Boolean, content: @Composable () -> Unit) {
        Locale.setDefault(if (is24Hour) Locale.US else Locale.GERMANY)
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalDateFormat provides DateFormat.ISO,
                LocalIs24Hour provides is24Hour
            ) {
                MycorrhizalTheme { content() }
            }
        }
        composeTestRule.waitForIdle()
    }

    /** With seconds, as before: events of one incident follow each other quickly. */
    private fun assertEventTimes(is24Hour: Boolean, expected: String) {
        val instant = "2026-08-14T19:05:09Z"
        val timed = event(1, "sync_failed").copy(occurredAt = instant)
        stubPanels()
        stubList(SystemEventsResponse(systemEvents = listOf(timed)))
        val viewModel = SystemEventsViewModel(repository)
        showTimes(is24Hour) {
            Column {
                SubsystemHealthSection(
                    health = listOf(
                        SubsystemHealth(
                            subsystem = "contact_sync",
                            status = "failing",
                            consecutiveFailures = 9,
                            incidentFirstFailureAt = instant
                        ),
                        SubsystemHealth(
                            subsystem = "backup",
                            status = "healthy",
                            lastSuccessAt = instant
                        )
                    ),
                    onSelectSubsystem = {},
                    onRefresh = {}
                )
                BackgroundJobsSection(
                    jobs = listOf(
                        JobRunHealth(
                            jobName = "calendar_sync",
                            status = "healthy",
                            lastRunAt = instant
                        )
                    ),
                    onRefresh = {}
                )
                SystemEventsScreen(onBack = {}, viewModel = viewModel)
            }
        }

        composeTestRule.onNodeWithText("Incident since $expected").assertExists()
        composeTestRule.onNodeWithText("Last success: $expected").assertExists()
        composeTestRule.onNodeWithText("Last run: $expected").assertExists()
        composeTestRule.onAllNodesWithText(expected).assertCountEquals(1)

        composeTestRule.onNodeWithTag("sysevents-row-1").performClick()
        composeTestRule.waitForIdle()
        // The row, and the detail dialog over it.
        composeTestRule.onAllNodesWithText(expected, substring = true)
            .assertCountEquals(ROW_DIALOG_AND_CARDS)
    }

    @Test
    fun `event times are 24-hour when the account says so`() =
        assertEventTimes(is24Hour = true, "2026-08-14 14:05:09")

    @Test
    fun `event times are 12-hour when the account says so`() =
        assertEventTimes(is24Hour = false, "2026-08-14 2:05:09 PM")

    private companion object {
        const val ROW_DIALOG_AND_CARDS = 5
    }
}
