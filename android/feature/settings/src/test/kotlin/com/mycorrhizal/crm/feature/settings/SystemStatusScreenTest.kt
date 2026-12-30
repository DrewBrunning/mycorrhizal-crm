package com.mycorrhizal.crm.feature.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescriptionExactly
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesInfo
import com.mycorrhizal.crm.domain.compat.ServerCapability
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.RAW_SERVER_TEXT
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.healthy
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.job
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.noConnection
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.notAnAdmin
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.outdated
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.withHealth
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.withJobs
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.withStorage
import com.mycorrhizal.crm.model.network.BuildInfo
import com.mycorrhizal.crm.model.network.DirectoryUsage
import com.mycorrhizal.crm.model.network.HealthCheckDetail
import com.mycorrhizal.crm.model.network.ImageUsage
import com.mycorrhizal.crm.model.network.SystemStatusConfig
import com.mycorrhizal.crm.model.network.SystemStatusConfigValidation
import com.mycorrhizal.crm.model.network.SystemStatusFilesystem
import com.mycorrhizal.crm.model.network.SystemStatusMigration
import com.mycorrhizal.crm.model.network.SystemStatusResponse
import com.mycorrhizal.crm.model.network.SystemStatusUpdate
import com.mycorrhizal.crm.model.network.SystemStatusUptime
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.LocalIs24Hour
import com.mycorrhizal.crm.ui.LocalServerCapabilities
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #3903: Settings > Administration > System status, over its real view model and a fake
 * server. TC numbers are the ticket's. Sections are found by their test tags,
 * "system-status-<section>", and a value by the label before it. The window is tall enough to show
 * every section without scrolling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h4000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SystemStatusScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val originalZone = TimeZone.getDefault()

    /** Six hours behind UTC in winter, so a time shown in UTC is a different time. */
    @Before
    fun pinZone() = TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))

    @After
    fun restoreZone() = TimeZone.setDefault(originalZone)

    private lateinit var server: FakeSystemStatusServer
    private lateinit var viewModel: SystemStatusViewModel
    private var backs = 0

    private fun show(
        fake: FakeSystemStatusServer,
        dateFormat: String = DateFormat.EU,
        is24Hour: Boolean = true
    ) {
        server = fake
        viewModel = fake.viewModel()
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalDateFormat provides dateFormat,
                LocalIs24Hour provides is24Hour
            ) {
                MycorrhizalTheme {
                    SystemStatusScreen(onBack = { backs++ }, viewModel = viewModel)
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    /** Shows [status], opening the screen the first time and refreshing it afterwards. */
    private fun show(status: SystemStatusResponse) {
        if (::server.isInitialized) {
            server.status = status
            composeTestRule.runOnUiThread { viewModel.load() }
            composeTestRule.waitForIdle()
        } else {
            show(FakeSystemStatusServer(status))
        }
        assertReadable()
    }

    /** Everything shown under [tag], however it is split into texts, in reading order. */
    private fun textIn(tag: String?): String = composeTestRule
        .onAllNodes(
            hasAnyAncestor(if (tag == null) isRoot() else hasTestTag("system-status-$tag")),
            useUnmergedTree = true
        )
        .fetchSemanticsNodes()
        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
        .joinToString(" ") { it.text }

    /** Whatever the server left out must not show up as a value of its own. */
    private fun assertReadable() {
        val text = textIn(null)
        listOf("null", "NaN", "Infinity").forEach { assertFalse("$it in: $text", it in text) }
        assertFalse("a raw timestamp in: $text", Regex("""\d{4}-\d\d-\d\dT""") in text)
        assertTrue("the screen is empty", SECTIONS.first() in text)
    }

    private fun assertRow(section: String, label: String, value: String) {
        val text = textIn(section)
        val row = Regex("""${Regex.escape(label)}[ :·]*${Regex.escape(value)}(?!\w)""")
        assertTrue("\"$label $value\" is not in $section: $text", row in text)
    }

    private fun assertIn(section: String, vararg texts: String) {
        val all = textIn(section)
        texts.forEach { assertTrue("\"$it\" is not in $section: $all", it in all) }
    }

    private fun assertNotIn(section: String?, vararg texts: String) {
        val all = textIn(section)
        texts.forEach { assertFalse("\"$it\" is in $section: $all", it in all) }
    }

    private fun assertShown(text: String) =
        composeTestRule.onAllNodes(hasText(text, substring = true)).onFirst().assertIsDisplayed()

    /** A button with this text, or an icon button with this name. */
    private fun button(name: String) =
        hasClickAction() and (hasText(name) or hasContentDescriptionExactly(name))

    private fun tap(name: String) {
        composeTestRule.onNode(button(name)).assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
    }

    private fun assertButton(name: String, shown: Boolean) =
        composeTestRule.onAllNodes(button(name)).assertCountEquals(if (shown) 1 else 0)

    private fun assertOverall(label: String) {
        assertIn("overall", label)
        composeTestRule.onNodeWithTag("system-status-overall", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    // --- Layout ----------------------------------------------------------------------------------

    @Test
    fun `TC4 the overall status and the six sections are shown in the ticket's order`() {
        show(outdated)

        composeTestRule.onNodeWithText("System Status").assertIsDisplayed()
        composeTestRule.onNodeWithText("Overall status", useUnmergedTree = true).assertIsDisplayed()
        assertOverall("Healthy")
        val tops = listOf("overall", "health", "version", "database", "storage", "config", "update")
            .map { composeTestRule.onNodeWithTag("system-status-$it", useUnmergedTree = true) }
            .onEach { it.assertIsDisplayed() }
            .map { it.fetchSemanticsNode().positionInRoot.y }
        assertEquals(tops.sorted(), tops)
        assertEquals("two sections start at the same place", tops.distinct(), tops)
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `every section has a heading that a screen reader can jump to`() {
        show(outdated)

        SECTIONS.forEach { title ->
            composeTestRule.onAllNodes(
                isHeading() and hasText(title, substring = true),
                useUnmergedTree = true
            ).onFirst().assertIsDisplayed()
        }
    }

    @Test
    fun `back leaves the screen`() {
        show(healthy)

        composeTestRule.onNodeWithContentDescription("Back").performClick()

        assertEquals(1, backs)
    }

    // --- Overall and health ----------------------------------------------------------------------

    @Test
    fun `each overall status is named in words`() {
        listOf("healthy" to "Healthy", "degraded" to "Degraded", "unhealthy" to "Unhealthy")
            .forEach { (token, label) ->
                show(healthy.copy(overall = token))
                assertOverall(label)
            }
    }

    @Test
    fun `the overall status is the server's, also when every check is fine`() {
        // A filling disk degrades `overall` but not `health.status`.
        show(healthy.copy(overall = "degraded"))

        assertOverall("Degraded")
        assertNotIn("overall", "Healthy")
    }

    @Test
    fun `the five checks are shown with their status in words`() {
        show(healthy)
        assertRow("health", "Database", "OK")
        assertRow("health", "Migrations", "OK")
        assertRow("health", "DB integrity check", "OK")
        assertRow("health", "Restore drill", "Not configured")
        assertRow("health", "Background jobs", "OK")

        show(
            healthy.withHealth {
                copy(
                    database = HealthCheckDetail("unhealthy", null),
                    migrations = HealthCheckDetail("degraded", null),
                    integrityCheck = HealthCheckDetail("not_configured", null),
                    restoreDrill = HealthCheckDetail("ok", null),
                    backgroundJobs = backgroundJobs.copy(status = "degraded")
                )
            }
        )
        // None of the failing ones came with a reason.
        assertRow("health", "Database", "Unhealthy")
        assertRow("health", "Migrations", "Degraded")
        assertRow("health", "DB integrity check", "Not configured")
        assertRow("health", "Restore drill", "OK")
        assertRow("health", "Background jobs", "Degraded")
    }

    @Test
    fun `the sixth data integrity check is shown when present and omitted when absent`() {
        // Issue #3903 decision: data_integrity is the sixth check; an older server omits it.
        show(
            healthy.withHealth {
                copy(dataIntegrity = HealthCheckDetail("ok", null))
            }
        )
        assertRow("health", "Data integrity check", "OK")

        show(healthy.withHealth { copy(dataIntegrity = null) })
        assertNotIn("health", "Data integrity check")
    }

    @Test
    fun `TC5 the reason of an unhealthy check and the name of a stuck job are shown`() {
        show(
            healthy.withHealth {
                copy(integrityCheck = HealthCheckDetail("unhealthy", "the last run reported error"))
            }.withJobs(job("contact_sync", "2026-12-20T19:00:00Z", locked = true, stuck = true))
        )

        assertRow("health", "DB integrity check", "Unhealthy")
        assertIn("health", "the last run reported error", "contact_sync")
        assertShown("the last run reported error")
        assertShown("contact_sync")
    }

    @Test
    fun `a stuck job and a locked one differ in words, an idle one is not listed`() {
        val idle = job("reminders", "2026-12-21T19:00:00Z")

        show(healthy.withJobs(idle, job("backup", locked = true, stuck = true)))
        val stuck = textIn("health")
        assertTrue(stuck, "backup" in stuck)
        assertRow("health", "backup", "Stuck")

        // This one has never finished a run.
        show(healthy.withJobs(idle, job("backup", locked = true)))
        val locked = textIn("health")
        assertTrue(locked, "backup" in locked)
        assertRow("health", "backup", "Running")

        assertNotEquals("stuck and locked read the same", stuck, locked)
        assertNotIn("health", "reminders")
    }

    @Test
    fun `a server without jobs still shows the check`() {
        show(healthy.withJobs())

        assertRow("health", "Background jobs", "OK")
    }

    @Test
    fun `integrations are shown with their status and reason`() {
        show(
            healthy.withHealth {
                copy(
                    integrations = mapOf(
                        "email" to HealthCheckDetail("ok", null),
                        "oidc" to HealthCheckDetail("degraded", "unreachable")
                    )
                )
            }
        )

        assertRow("health", "email", "OK")
        assertRow("health", "oidc", "Degraded")
        assertIn("health", "unreachable")
    }

    @Test
    fun `values of a newer server are shown as they are`() {
        show(
            healthy.copy(
                overall = "on_fire",
                config = SystemStatusConfig(emptyList(), mapOf("time_travel" to true))
            ).withHealth {
                copy(
                    database = HealthCheckDetail("tired", null),
                    integrations = mapOf("carrier_pigeon" to HealthCheckDetail("lost", null))
                )
            }.withStorage { copy(threshold = "overflowing", usagePercent = 78) }
        )

        assertOverall("on_fire")
        assertRow("health", "Database", "tired")
        assertRow("health", "carrier_pigeon", "lost")
        assertRow("config", "time_travel", "On")
        assertIn("storage", "78%")
        assertNotIn("storage", "Critical")
    }

    @Test
    fun `a value the server left empty reads as a dash, not as healthy or as nothing`() {
        show(
            healthy.copy(
                overall = "",
                version = BuildInfo(version = ""),
                database = healthy.database.copy(sqliteVersion = "", journalMode = "")
            ).withHealth {
                copy(database = HealthCheckDetail(), restoreDrill = HealthCheckDetail())
            }
        )

        assertOverall("—")
        assertRow("health", "Database", "—")
        assertRow("health", "Restore drill", "—")
        assertRow("version", "Version", "—")
        assertRow("database", "SQLite version", "—")
        assertRow("database", "Journal mode", "—")
    }

    /** `last_run_at` is the last successful run, or the start of a first one: neither is "since". */
    @Test
    fun `a running or stuck job is shown without a time`() {
        listOf(false, true).forEach { stuck ->
            val started = "2026-12-20T19:00:00Z"
            show(healthy.withJobs(job("contact_sync", started, locked = true, stuck = stuck)))

            assertIn("health", "contact_sync")
            assertNotIn("health", "20.12.2026", "13:00")
        }
    }

    // --- Screen reader and large text ------------------------------------------------------------

    /** One node of the merged tree is one stop for a screen reader. */
    private fun assertOneStop(vararg texts: String) {
        val matcher = texts.map { hasText(it) }.reduce { all, next -> all and next }
        composeTestRule.onAllNodes(matcher).assertCountEquals(1)
    }

    @Test
    fun `a label and its value are one stop, a check's reason included`() {
        show(
            healthy.withHealth {
                copy(integrityCheck = HealthCheckDetail("unhealthy", "the last run reported error"))
            }
        )

        assertOneStop("DB integrity check", "Unhealthy", "the last run reported error")
        assertOneStop("Database", "OK")
        assertOneStop("Database size", "1.5 GB")
        assertOneStop("SQLite version", "3.45.1")
    }

    @Test
    fun `the overall status is one stop that is read out once when it changes`() {
        show(healthy)

        listOf("healthy" to "Healthy", "degraded" to "Degraded").forEach { (token, label) ->
            show(healthy.copy(overall = token))
            val node = composeTestRule
                .onNodeWithContentDescription("Overall status, $label")
                .fetchSemanticsNode()
            assertEquals(
                LiveRegionMode.Polite,
                node.config.getOrNull(SemanticsProperties.LiveRegion)
            )
            // Its texts are not stops or announcements of their own.
            composeTestRule.onAllNodes(hasText("Overall status")).assertCountEquals(0)
            composeTestRule.onAllNodes(hasText(label)).assertCountEquals(0)
        }
    }

    private fun textBounds(text: String) = composeTestRule
        .onNodeWithText(text, useUnmergedTree = true)
        .fetchSemanticsNode()
        .boundsInRoot

    @Test
    fun `a label that fits keeps its value beside it, in the same column`() {
        show(healthy)

        listOf("SQLite version" to "3.45.1", "Journal mode" to "wal").forEach { (label, value) ->
            assertEquals(textBounds(label).top, textBounds(value).top, 0f)
            // 16dp of padding, 42% of what is left beside the 8dp gap, then the gap.
            assertEquals(180f, textBounds(value).left, 1f)
        }
    }

    @Test
    @Config(qualifiers = "+de-rDE-w320dp")
    fun `a label with a word too long for its column has its value below it`() {
        show(FakeSystemStatusServer(healthy))

        val label = textBounds("Hintergrundaufträge")
        val value = composeTestRule
            .onAllNodes(
                hasText("OK") and hasAnyAncestor(hasTestTag("system-status-health")),
                useUnmergedTree = true
            )
            .fetchSemanticsNodes()
            .last()
            .boundsInRoot
        assertTrue("$value is not below $label", value.top >= label.bottom)
        assertEquals(label.left, value.left, 0f)
        // Still one stop, read as the label and then the value.
        val row = composeTestRule.onNode(hasText("Hintergrundaufträge")).fetchSemanticsNode()
        assertEquals(
            listOf("Hintergrundaufträge", "OK"),
            row.config[SemanticsProperties.Text].map { it.text }
        )
    }

    private fun statusBounds() = composeTestRule
        .onNodeWithTag("system-status-overall", useUnmergedTree = true)
        .fetchSemanticsNode()
        .boundsInRoot

    private fun buttonBounds(name: String) =
        composeTestRule.onNode(button(name)).fetchSemanticsNode().boundsInRoot

    @Test
    fun `Refresh stands beside the status when both fit`() {
        show(healthy)

        val status = statusBounds()
        val refresh = buttonBounds(REFRESH)
        val screen = composeTestRule.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("$refresh is below $status", refresh.top < status.bottom)
        assertTrue("$refresh is not at the end of $screen", screen.right - refresh.right < 40f)
    }

    @Test
    @Config(qualifiers = "+de-rDE", fontScale = 2f)
    fun `large German text moves Refresh down instead of breaking the status word`() {
        show(FakeSystemStatusServer(healthy.copy(overall = "degraded")))

        val layouts = mutableListOf<TextLayoutResult>()
        composeTestRule.onNodeWithText("Beeinträchtigt", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1, layouts.single().lineCount)
        val status = statusBounds()
        val refresh = buttonBounds("Aktualisieren")
        assertTrue("$refresh is not below $status", refresh.top >= status.bottom)
    }

    // --- Version and uptime ----------------------------------------------------------------------

    @Test
    fun `version, commit and dates are shown, day first and 24-hour`() {
        show(healthy)

        assertRow("version", "Version", "v1.10.0")
        assertRow("version", "Commit", "abc123")
        assertRow("version", "Build date", "19.12.2026 20:03")
        assertRow("version", "Started at", "21.12.2026 13:05")
        assertRow("storage", "Projected full", "14.03.2027")
    }

    @Test
    fun `the dates follow a month-first and 12-hour preference`() {
        show(FakeSystemStatusServer(healthy), DateFormat.US, is24Hour = false)

        assertRow("version", "Build date", "12/19/2026 8:03 PM")
        assertRow("version", "Started at", "12/21/2026 1:05 PM")
        assertRow("storage", "Projected full", "03/14/2027")
        assertReadable()
    }

    @Test
    fun `a build without commit and build date shows its version`() {
        show(healthy.copy(version = BuildInfo("dev", null, null)))

        assertRow("version", "Version", "dev")
        assertRow("version", "Started at", "21.12.2026 13:05")
    }

    @Test
    fun `the uptime reads as on the web`() {
        listOf(
            90_061L to "1d 1h 1m 1s",
            0L to "0s",
            59L to "59s",
            3_600L to "1h 0s",
            86_400L to "1d 0h 0m 0s"
        ).forEach { (seconds, text) ->
            show(healthy.copy(uptime = SystemStatusUptime(healthy.uptime.startedAt, seconds)))
            assertRow("version", "Uptime", text)
        }
    }

    // --- Database and migrations -----------------------------------------------------------------

    @Test
    fun `the database section shows SQLite and the migrations`() {
        show(healthy)

        assertRow("database", "SQLite version", "3.45.1")
        assertRow("database", "Journal mode", "wal")
        assertRow("database", "WAL file size", "4.0 KB")
        assertRow("database", "Applied", "57")
        assertRow("database", "Latest", "57")
        assertRow("database", "Pending", "0")
        assertRow("database", "Dirty", "No")
    }

    @Test
    fun `pending and dirty migrations and an absent WAL file are shown`() {
        show(
            healthy.copy(
                migration = SystemStatusMigration(55, 57, 2, true),
                database = healthy.database.copy(walBytes = 0)
            )
        )

        assertRow("database", "Applied", "55")
        assertRow("database", "Latest", "57")
        assertRow("database", "Pending", "2")
        assertRow("database", "Dirty", "Yes")
        assertRow("database", "WAL file size", "0 B")
    }

    // --- Storage ---------------------------------------------------------------------------------

    @Test
    fun `storage shows the sizes, the usage and all three growth figures`() {
        show(healthy)

        assertRow("storage", "Database size", "1.5 GB")
        assertIn("storage", "64.0 GB", "100.0 GB", "36%")
        assertNotIn("storage", "Warning", "Critical")
        val text = textIn("storage")
        listOf("7" to "7.0 MB", "30" to "30.0 MB", "90" to "90.0 MB").forEach { (days, size) ->
            val row = Regex("""Growth \($days days\)(?:(?!Growth \().)*?(?<![\d.])$size""")
            assertTrue("no growth of $size over $days days: $text", row in text)
        }
    }

    @Test
    fun `TC6 growth, projection and usage that the server does not know are left out`() {
        show(
            healthy.withStorage {
                copy(
                    growth7dBytes = null,
                    growth30dBytes = null,
                    growth90dBytes = null,
                    projectedFullAt = null,
                    usagePercent = null
                )
            }
        )

        assertRow("storage", "Database size", "1.5 GB")
        assertNotIn("storage", "Growth", "Projected", "%")
        val text = textIn("storage")
        assertFalse(text, Regex("""(?<![\d.])0(\.0)? ?(B|KB|MB|GB|TB)\b""") in text)
    }

    @Test
    fun `TC6 only the missing growth figure is left out`() {
        show(healthy.withStorage { copy(growth90dBytes = null) })

        assertIn("storage", "Growth (7 days)", "Growth (30 days)", "Projected full")
        assertNotIn("storage", "Growth (90 days)")
    }

    @Test
    fun `a growth of zero is a value and is shown`() {
        show(healthy.withStorage { copy(growth30dBytes = 0) })

        assertIn("storage", "Growth (30 days)", "0 B")
    }

    @Test
    fun `a database that shrank does not read as unchanged or as grown`() {
        show(healthy)
        val grown = textIn("storage")
        show(healthy.withStorage { copy(growth30dBytes = -31_457_280) })

        val shrunk = textIn("storage")
        assertIn("storage", "Growth (30 days)", "30.0 MB")
        assertFalse(shrunk, Regex("""(?<![\d.])0 B""") in shrunk)
        assertNotEquals("the same as growth", grown, shrunk)
    }

    @Test
    fun `storage directories show path, size, file count and the truncated marker`() {
        show(
            healthy.withStorage {
                copy(
                    directories = listOf(
                        DirectoryUsage("/data/photos", 1536, 12, truncated = true)
                    )
                )
            }
        )

        assertIn("storage", "/data/photos", "1.5 KB", "12 files", "approx.")
    }

    @Test
    fun `a directory with one file is counted in the singular`() {
        show(
            healthy.withStorage {
                copy(directories = listOf(DirectoryUsage("/data/photos", 1536, 1, false)))
            }
        )

        assertIn("storage", "1 file")
        assertNotIn("storage", "1 files", "approx.")
    }

    /** The image group's part of the storage section: from its title on, up to its last row. */
    private fun imageGroup(lastValue: String): String {
        val text = textIn("storage")
        assertTrue("no Images group in: $text", "Images " in text)
        return text.substringAfter("Images ").substringBefore(lastValue) + lastValue
    }

    @Test
    fun `the images are one group, the total first and then each owner kind`() {
        show(healthy.withStorage { copy(images = FakeSystemStatusServer.images) })

        assertEquals(
            "Total 12 · 4.0 MB Activities 3 · 1.0 MB Notes 2 · 512.0 KB Contacts 7 · 2.5 MB",
            imageGroup(lastValue = "7 · 2.5 MB")
        )
        assertOneStop("Total", "12 · 4.0 MB")
        assertOneStop("Contacts", "7 · 2.5 MB")
    }

    @Test
    fun `a server without any image shows zeros`() {
        show(healthy.withStorage { copy(images = ImageUsage()) })

        assertRow("storage", "Total", "0 · 0 B")
        assertRow("storage", "Activities", "0 · 0 B")
        assertRow("storage", "Notes", "0 · 0 B")
        assertRow("storage", "Contacts", "0 · 0 B")
    }

    @Test
    fun `an older server without the images field shows no image group`() {
        show(healthy.withStorage { copy(images = null) })

        assertRow("storage", "Database size", "1.5 GB")
        assertNotIn("storage", "Images", "Total", "Activities", "Notes", "Contacts")
    }

    @Test
    fun `the usage percentage is part of the filesystem row, not a bare number`() {
        show(healthy)

        assertRow("storage", "Filesystem", "36.0 GB of 100.0 GB used (36%)")
    }

    @Test
    @Config(qualifiers = "+fr-rFR")
    fun `the usage percentage is written as the locale writes it`() {
        show(FakeSystemStatusServer())

        // French puts a (non-breaking) space before the percent sign.
        assertTrue(textIn("storage"), Regex("""36\h%""").containsMatchIn(textIn("storage")))
    }

    @Test
    fun `a warning and a critical threshold are named in words with the percentage`() {
        show(healthy.withStorage { copy(threshold = "warning", usagePercent = 78) })
        assertIn("storage", "Warning: 78% of storage used")
        assertNotIn("storage", "Critical")

        show(healthy.withStorage { copy(threshold = "critical", usagePercent = 93) })
        assertIn("storage", "Critical: 93% of storage used")
        assertNotIn("storage", "Warning")

        show(healthy.withStorage { copy(threshold = null, usagePercent = 78) })
        assertIn("storage", "78%")
        assertNotIn("storage", "Warning", "Critical")
    }

    @Test
    fun `a disk that cannot be read and a projection in the past do not break the section`() {
        show(
            healthy.withStorage {
                copy(
                    filesystem = SystemStatusFilesystem(0, 0),
                    usagePercent = null,
                    projectedFullAt = "2026-11-02T18:30:00Z"
                )
            }
        )

        assertRow("storage", "Database size", "1.5 GB")
        assertRow("storage", "Projected full", "02.11.2026")
    }

    // --- Configuration ---------------------------------------------------------------------------

    @Test
    fun `validation messages are shown with their field, a clean configuration says so`() {
        show(healthy)
        assertIn("config", "Validation", PASS)

        show(
            healthy.copy(
                config = healthy.config.copy(
                    validation = listOf(
                        SystemStatusConfigValidation("SMTP_HOST", "SMTP needs a host"),
                        SystemStatusConfigValidation("SMTP_HOST", "SMTP needs a port"),
                        SystemStatusConfigValidation("JWT_SECRET_KEY", "the key is too short")
                    )
                )
            )
        )
        assertIn(
            "config",
            "SMTP_HOST",
            "SMTP needs a host",
            "SMTP needs a port",
            "JWT_SECRET_KEY",
            "the key is too short"
        )
        // Red is not the only sign that these are problems.
        assertIn("config", "Validation")
        assertNotIn("config", PASS)
    }

    @Test
    fun `every feature is listed as on or off in words`() {
        val labels = mapOf(
            "carddav" to "CardDAV",
            "caldav" to "CalDAV",
            "oidc" to "OIDC",
            "email" to "Email",
            "metrics" to "Metrics",
            "db_integrity_check" to "DB integrity check",
            "db_restore_drill" to "DB restore drill"
        )
        // Both ways round, so a label cannot be right by accident.
        listOf(true, false).forEach { first ->
            val features = labels.keys.withIndex().associate { (i, key) ->
                key to ((i % 2 == 0) == first)
            }
            show(healthy.copy(config = SystemStatusConfig(emptyList(), features)))
            features.forEach { (key, on) ->
                assertRow("config", labels.getValue(key), if (on) "On" else "Off")
            }
        }
    }

    @Test
    fun `a server without features still shows the configuration`() {
        show(healthy.copy(config = SystemStatusConfig(emptyList(), emptyMap())))

        assertIn("config", "Configuration", PASS)
    }

    // --- Update ----------------------------------------------------------------------------------

    @Test
    fun `TC7 an available update is announced with its version`() {
        show(outdated)

        assertIn("update", "Update available: 1.11.0")
        assertShown("Update available: 1.11.0")
    }

    @Test
    fun `the update section is hidden when the check is off or the latest version is unknown`() {
        listOf(
            healthy.update.copy(enabled = false),
            healthy.update.copy(enabled = true, latest = null),
            healthy.update.copy(enabled = true, latest = "")
        ).forEach { update ->
            show(healthy.copy(update = update))
            assertNotIn(null, "Update check")
        }
    }

    @Test
    fun `the update section says when the app is on the latest release`() {
        listOf(false, null).forEach { available ->
            show(healthy.copy(update = outdated.update.copy(updateAvailable = available)))
            assertIn("update", "Update check", "You are running the latest release.")
            assertNotIn(null, "Update available")
        }
    }

    @Test
    fun `TC7 no update is announced unless the server says there is one`() {
        val upToDate = outdated.update.copy(updateAvailable = false)
        listOf(
            upToDate,
            upToDate.copy(updateAvailable = null),
            // The lookup failed.
            SystemStatusUpdate(true, "1.10.0", null, null, null),
            // The check is turned off.
            SystemStatusUpdate(false, null, null, null, null),
            // Nothing to name, so nothing to announce.
            outdated.update.copy(latest = null)
        ).forEach { update ->
            show(healthy.copy(update = update))
            assertNotIn(null, "Update available")
        }
    }

    // --- Loading, refreshing and errors ----------------------------------------------------------

    private fun complete(gate: CompletableDeferred<Unit>) {
        composeTestRule.runOnUiThread { gate.complete(Unit) }
        composeTestRule.waitForIdle()
    }

    private fun assertSnapshot(shown: Boolean) = composeTestRule
        .onAllNodes(hasTestTag("system-status-health"), useUnmergedTree = true)
        .assertCountEquals(if (shown) 1 else 0)

    @Test
    fun `TC4 nothing is claimed about the server while the first answer is on its way`() {
        val gate = CompletableDeferred<Unit>()
        show(FakeSystemStatusServer().apply { gates += gate })

        composeTestRule.onNodeWithText("System Status").assertIsDisplayed()
        assertSnapshot(shown = false)
        assertNotIn(null, "Healthy", "Couldn't reach")
        assertButton(RETRY, shown = false)

        complete(gate)

        assertSnapshot(shown = true)
        assertOverall("Healthy")
    }

    @Test
    fun `TC8 Refresh keeps the values on screen until the new ones are there`() {
        show(healthy)
        val gate = CompletableDeferred<Unit>()
        server.gates += gate
        server.status = healthy.copy(
            overall = "degraded",
            migration = SystemStatusMigration(57, 58, 1, false)
        )

        tap(REFRESH)
        assertOverall("Healthy")
        assertRow("database", "Pending", "0")

        complete(gate)
        assertOverall("Degraded")
        assertRow("database", "Pending", "1")
        assertEquals(2, server.requests)
    }

    @Test
    fun `a double tap on Refresh sends one request`() {
        show(healthy)
        val gate = CompletableDeferred<Unit>()
        server.gates += gate

        tap(REFRESH)
        // Disabled, or gone while it runs, is as good as ignored.
        if (composeTestRule.onAllNodes(button(REFRESH)).fetchSemanticsNodes().isNotEmpty()) {
            composeTestRule.onNode(button(REFRESH)).performClick()
            composeTestRule.waitForIdle()
        }
        complete(gate)
        assertEquals(2, server.requests)

        // It is not used up.
        tap(REFRESH)
        assertEquals(3, server.requests)
    }

    @Test
    fun `TC9 a failed refresh keeps the values and offers Retry, which clears the error`() {
        show(healthy)
        server.error = noConnection()
        server.status = healthy.copy(overall = "unhealthy")

        tap(REFRESH)

        assertShown(OFFLINE)
        assertOverall("Healthy")
        assertRow("version", "Version", "v1.10.0")
        composeTestRule.assertAccessibleSemantics()

        server.error = null
        tap(RETRY)

        assertNotIn(null, OFFLINE)
        assertButton(RETRY, shown = false)
        assertOverall("Unhealthy")
        assertEquals(3, server.requests)
    }

    @Test
    fun `TC10 a failed first load shows the error with Retry and no values`() {
        show(FakeSystemStatusServer().apply { error = noConnection() })

        assertShown(OFFLINE)
        assertSnapshot(shown = false)
        composeTestRule.assertAccessibleSemantics()

        server.error = null
        tap(RETRY)

        assertNotIn(null, OFFLINE)
        assertButton(RETRY, shown = false)
        assertOverall("Healthy")
    }

    @Test
    fun `someone who is no longer an admin is told so, in the app's own words`() {
        show(FakeSystemStatusServer().apply { error = notAnAdmin() })

        assertShown("Admin access required")
        assertNotIn(null, RAW_SERVER_TEXT)
        assertSnapshot(shown = false)
    }

    // --- The row in Administration ---------------------------------------------------------------

    private val opened = mutableListOf<String>()

    private fun showAdministration(capabilities: ServerCapabilitiesInfo) {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalServerCapabilities provides capabilities) {
                MycorrhizalTheme {
                    AdministrationSettingsScreen(
                        onBack = {},
                        onManageUsers = { opened += "users" },
                        onSystemEvents = { opened += "events" },
                        onSystemStatus = { opened += "status" }
                    )
                }
            }
        }
        composeTestRule.onNodeWithText("Administration").assertIsDisplayed()
    }

    /** The rows' titles from top to bottom. */
    private fun rows(): List<String> = composeTestRule
        .onAllNodes(hasClickAction() and hasText("", substring = true))
        .fetchSemanticsNodes()
        .sortedBy { it.positionInRoot.y }
        .map { it.config[SemanticsProperties.Text].first().text }

    @Test
    fun `TC4 the row is directly below System events and opens the screen`() {
        showAdministration(
            ServerCapabilitiesInfo(capabilities = setOf(ServerCapability.REGISTRATION))
        )

        assertEquals(listOf("User Management", "System Events", "System Status"), rows())
        composeTestRule.onNodeWithText("System Status").performClick()
        assertEquals(listOf("status"), opened)
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `a server whose capabilities are unknown gets the row`() {
        showAdministration(ServerCapabilitiesInfo.Unknown)

        assertEquals("System Status", rows().lastOrNull())
    }

    @Test
    fun `TC11 a server without registration does not get the row`() {
        showAdministration(ServerCapabilitiesInfo(capabilities = setOf(ServerCapability.CONTACTS)))

        composeTestRule.onNodeWithText("System Status").assertDoesNotExist()
    }

    @Test
    fun `TC11 the on-device server does not get the row`() {
        showAdministration(
            ServerCapabilitiesInfo(
                deployment = ServerCapabilitiesInfo.DEPLOYMENT_EMBEDDED,
                capabilities = setOf(ServerCapability.CONTACTS)
            )
        )

        composeTestRule.onNodeWithText("System Status").assertDoesNotExist()
    }

    @Test
    fun `the route is the ticket's`() =
        assertEquals("admin/system-status", SettingsRoutes.SYSTEM_STATUS)

    private companion object {
        /** The web's titles; the third covers two of its sections and has no text there. */
        val SECTIONS = listOf(
            "Health checks",
            "Version & uptime",
            "Database & migrations",
            "Storage",
            "Configuration",
            "Update check"
        )

        const val PASS = "All configuration checks pass."
        const val REFRESH = "Refresh"
        const val RETRY = "Retry"
        const val OFFLINE = "Couldn't reach the server"
    }
}
