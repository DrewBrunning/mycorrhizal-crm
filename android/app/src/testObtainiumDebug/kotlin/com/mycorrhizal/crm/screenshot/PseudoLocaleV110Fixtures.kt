package com.mycorrhizal.crm.screenshot

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.mycorrhizal.crm.domain.about.AppBuildInfo
import com.mycorrhizal.crm.domain.repository.DeviceGrantSummary
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.domain.repository.UnsentSummary
import com.mycorrhizal.crm.feature.settings.AccountSettingsContent
import com.mycorrhizal.crm.feature.settings.BirthdayFilterContent
import com.mycorrhizal.crm.feature.settings.BirthdayFilterUiState
import com.mycorrhizal.crm.feature.settings.CalendarSyncContent
import com.mycorrhizal.crm.feature.settings.CalendarSyncUiState
import com.mycorrhizal.crm.feature.settings.CardDavSyncScopeContent
import com.mycorrhizal.crm.feature.settings.CardDavSyncScopeUiState
import com.mycorrhizal.crm.feature.settings.DataContent
import com.mycorrhizal.crm.feature.settings.DataUiState
import com.mycorrhizal.crm.feature.settings.DeleteAccountContent
import com.mycorrhizal.crm.feature.settings.DeleteAccountUiState
import com.mycorrhizal.crm.feature.settings.DeviceGrantsContent
import com.mycorrhizal.crm.feature.settings.DeviceGrantsUiState
import com.mycorrhizal.crm.feature.settings.FeedsContent
import com.mycorrhizal.crm.feature.settings.FeedsUiState
import com.mycorrhizal.crm.feature.settings.SelfContactUiState
import com.mycorrhizal.crm.feature.settings.SessionsContent
import com.mycorrhizal.crm.feature.settings.SessionsUiState
import com.mycorrhizal.crm.feature.settings.SettingsUiState
import com.mycorrhizal.crm.feature.settings.SystemStatusScreenContent
import com.mycorrhizal.crm.feature.settings.SystemStatusUiState
import com.mycorrhizal.crm.model.network.BackgroundJobStatus
import com.mycorrhizal.crm.model.network.BackgroundJobsCheck
import com.mycorrhizal.crm.model.network.BuildInfo
import com.mycorrhizal.crm.model.network.CalendarSubscription
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.ContactSubscription
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.DeepHealth
import com.mycorrhizal.crm.model.network.Feed
import com.mycorrhizal.crm.model.network.HealthCheckDetail
import com.mycorrhizal.crm.model.network.SessionInfo
import com.mycorrhizal.crm.model.network.SystemStatusConfig
import com.mycorrhizal.crm.model.network.SystemStatusDatabase
import com.mycorrhizal.crm.model.network.SystemStatusFilesystem
import com.mycorrhizal.crm.model.network.SystemStatusMigration
import com.mycorrhizal.crm.model.network.SystemStatusResponse
import com.mycorrhizal.crm.model.network.SystemStatusStorage
import com.mycorrhizal.crm.model.network.SystemStatusUpdate
import com.mycorrhizal.crm.model.network.SystemStatusUptime
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme

/**
 * Issue #4462: en-XA pseudo-locale fixtures for the ten v1.10 settings screens,
 * matching the loaded states in `:feature:settings`'s `V110SettingsScreenshotFixtures`.
 *
 * Every `*_USER_CONTENT` allowlist contains strictly user-entered or
 * server-reported data values (circle names, subscription URLs, device labels,
 * version/build identifiers, IPs) — never UI copy.
 */
internal object PseudoLocaleV110Fixtures {

    private val SAMPLE_CIRCLES = listOf(
        Circle(id = "c-friends", name = "Friends", color = "green"),
        Circle(id = "c-family", name = "Family", color = "blue"),
        Circle(id = "c-work", name = "Work", color = "purple")
    )

    val CARDDAV_SCOPE_STATE = CardDavSyncScopeUiState(
        mode = "include",
        selectedIds = setOf("c-friends", "c-family"),
        defaultCircleId = "c-friends",
        circles = SAMPLE_CIRCLES,
        inScopeCount = 24,
        totalCount = 48,
        hasCounts = true,
        canSave = true,
        isLoading = false
    )

    val CARDDAV_SCOPE_USER_CONTENT: Set<String> = setOf("Friends", "Family", "Work")

    val CONTACT_SYNC_STATE = CalendarSyncUiState(
        calendars = listOf(
            CalendarSubscription(
                id = 1,
                name = "Personal Calendar",
                url = "https://cal.example.com/personal.ics",
                syncEnabled = true,
                lastSyncedAt = "2026-12-22T08:15:30Z",
                lastSyncStatus = "ok",
                lastSuccessAt = "2026-12-22T08:15:30Z"
            )
        ),
        contactSubscriptions = listOf(
            ContactSubscription(
                id = 1,
                name = "Family",
                url = "https://dav.example.com/addressbooks/family/",
                username = "ada",
                hasPassword = true,
                syncEnabled = true,
                lastSyncedAt = "2026-12-22T08:15:30Z",
                lastSyncStatus = "ok",
                lastSuccessAt = "2026-12-22T08:15:30Z"
            ),
            ContactSubscription(
                id = 2,
                name = "Work",
                url = "https://work.example.com/dav/contacts/",
                syncEnabled = false,
                pendingConflicts = 2
            )
        ),
        isLoading = false
    )

    val CONTACT_SYNC_USER_CONTENT: Set<String> = setOf(
        "Personal Calendar",
        "Family",
        "Work",
        "https://cal.example.com/personal.ics —",
        "https://dav.example.com/addressbooks/family/ —",
        "https://work.example.com/dav/contacts/ —"
    )

    val FEEDS_STATE = FeedsUiState(
        feeds = listOf(
            Feed(
                id = "f-weekly",
                name = "Weekly",
                kind = "aggregate",
                entityId = "",
                detail = "headlines",
                createdAt = "2026-11-02T08:15:00Z",
                lastAccessedAt = null
            ),
            Feed(
                id = "f-ada",
                name = "Ada",
                kind = "contact",
                entityId = "c3a1f0de-1111-4222-8333-944455556666",
                detail = "full",
                createdAt = "2026-11-01T08:15:00Z",
                lastAccessedAt = "2026-12-22T19:05:42Z"
            )
        ),
        hasLoaded = true,
        isLoading = false
    )

    val FEEDS_USER_CONTENT: Set<String> = setOf("Weekly", "Ada", "22.12.2026 19:05")

    private val CHECK_OK = HealthCheckDetail(status = "ok", reason = null)

    val SYSTEM_STATUS_STATE = SystemStatusUiState(
        status = SystemStatusResponse(
            overall = "healthy",
            health = DeepHealth(
                status = "healthy",
                database = CHECK_OK,
                migrations = CHECK_OK,
                integrityCheck = CHECK_OK,
                restoreDrill = HealthCheckDetail(status = "not_configured", reason = null),
                backgroundJobs = BackgroundJobsCheck(
                    status = "ok",
                    reason = null,
                    jobs = listOf(
                        BackgroundJobStatus(
                            name = "reminders",
                            lastRunAt = "2026-12-21T19:00:00Z"
                        )
                    )
                ),
                integrations = emptyMap()
            ),
            version = BuildInfo(
                version = "v1.10.0",
                commit = "abc123",
                buildDate = "2026-12-20T02:03:04Z"
            ),
            uptime = SystemStatusUptime(
                startedAt = "2026-12-21T19:05:42Z",
                uptimeSeconds = 90_061
            ),
            migration = SystemStatusMigration(
                applied = 57,
                latest = 57,
                pending = 0,
                dirty = false
            ),
            config = SystemStatusConfig(
                validation = emptyList(),
                features = mapOf("carddav" to true, "oidc" to false)
            ),
            database = SystemStatusDatabase(
                sqliteVersion = "3.45.1",
                journalMode = "wal",
                walBytes = 4096
            ),
            storage = SystemStatusStorage(
                databaseBytes = 1_610_612_736,
                filesystem = SystemStatusFilesystem(
                    freeBytes = 68_719_476_736,
                    totalBytes = 107_374_182_400
                ),
                directories = emptyList(),
                growth7dBytes = 7_340_032,
                growth30dBytes = 31_457_280,
                growth90dBytes = 94_371_840,
                projectedFullAt = "2027-03-15T02:30:00Z",
                usagePercent = 36,
                threshold = "ok"
            ),
            update = SystemStatusUpdate(
                enabled = true,
                current = "1.10.0",
                latest = "1.10.0",
                updateAvailable = false,
                checkedAt = "2026-12-22T18:00:00Z"
            )
        ),
        isLoading = false
    )

    val SYSTEM_STATUS_USER_CONTENT: Set<String> = setOf(
        "v1.10.0",
        "abc123",
        "20.12.2026 02:03",
        "21.12.2026 19:05",
        "1d 1h 1m 1s",
        "3.45.1",
        "wal",
        "57",
        "0",
        "1.5 GB",
        "4.0 KB",
        "64.0 GB",
        "7.0 MB",
        "30.0 MB",
        "90.0 MB",
        "(36%)",
        "15.03.2027",
        "1.10.0",
        "22.12.2026 18:00",
        "carddav",
        "oidc"
    )

    val BIRTHDAY_FILTER_STATE = BirthdayFilterUiState(
        mode = "include",
        selectedIds = setOf("c-friends", "c-family"),
        circles = SAMPLE_CIRCLES,
        canSave = true,
        isLoading = false
    )

    val BIRTHDAY_FILTER_USER_CONTENT: Set<String> = setOf("Friends", "Family", "Work")

    val DELETE_ACCOUNT_STATE = DeleteAccountUiState(
        isLoading = false,
        needsCode = true,
        authenticatorApp = true,
        canProveWithPasskey = true
    )

    val DELETE_ACCOUNT_USER_CONTENT: Set<String> = emptySet()

    val SESSIONS_STATE = SessionsUiState(
        sessions = listOf(
            SessionInfo(
                id = "sid-this",
                createdAt = "2026-11-02T08:15:00Z",
                lastSeenAt = "2026-12-22T19:05:42Z",
                expiresAt = "2027-01-05T03:30:00Z",
                userAgent = "Android",
                ip = "203.0.113.4",
                current = true
            ),
            SessionInfo(
                id = "sid-laptop",
                createdAt = "2026-11-03T08:15:00Z",
                lastSeenAt = "2026-12-20T10:07:00Z",
                expiresAt = "2027-01-09T16:45:00Z",
                userAgent = "Linux",
                ip = "198.51.100.9"
            )
        ),
        isLoading = false
    )

    val SESSIONS_USER_CONTENT: Set<String> = setOf(
        "Android",
        "Linux",
        "203.0.113.4",
        "198.51.100.9",
        "22.12.2026 19:05",
        "05.01.2027 03:30",
        "20.12.2026 10:07",
        "09.01.2027 16:45"
    )

    val DEVICE_GRANTS_STATE = DeviceGrantsUiState(
        devices = listOf(
            DeviceGrantSummary(
                id = 1L,
                label = "Pixel 8a",
                createdAt = "2026-11-01T10:00:00Z",
                lastUsedAt = "2026-12-22T19:05:42Z",
                revokedAt = null
            ),
            DeviceGrantSummary(
                id = 2L,
                label = "Pixel Tablet",
                createdAt = "2026-11-15T14:30:00Z",
                lastUsedAt = null,
                revokedAt = null
            )
        ),
        isLoading = false
    )

    val DEVICE_GRANTS_USER_CONTENT: Set<String> = setOf("Pixel 8a", "Pixel Tablet")

    val ACCOUNT_SETTINGS_STATE = SettingsUiState(
        session = SessionState(
            serverUrl = "https://crm.example.com",
            username = "ada",
            isAdmin = true
        ),
        buildInfo = AppBuildInfo(
            versionName = "1.10.0",
            versionCode = 1100,
            buildType = "release",
            flavor = "obtainium",
            applicationId = "com.mycorrhizal.crm"
        )
    )

    val SELF_CONTACT_STATE = SelfContactUiState(
        isSet = true,
        contact = ContactSummary(
            id = 7,
            firstname = "Ada",
            lastname = "Lovelace",
            fn = "Ada Lovelace"
        ),
        isLoading = false
    )

    val SELF_CONTACT_USER_CONTENT: Set<String> = setOf(
        "Ada Lovelace",
        "https://crm.example.com",
        "ada"
    )

    val DATA_STATE = DataUiState(
        unsent = UnsentSummary(unsent = 3, losses = 1, unseenLosses = 1)
    )

    val DATA_USER_CONTENT: Set<String> = emptySet()
}

@Composable
internal fun PseudoCardDavSyncScopeScreen() {
    MycorrhizalTheme(darkTheme = false) {
        CardDavSyncScopeContent(state = PseudoLocaleV110Fixtures.CARDDAV_SCOPE_STATE)
    }
}

@Composable
internal fun PseudoContactSyncScreen() {
    MycorrhizalTheme(darkTheme = false) {
        CalendarSyncContent(state = PseudoLocaleV110Fixtures.CONTACT_SYNC_STATE)
    }
}

@Composable
internal fun PseudoFeedsScreen() {
    MycorrhizalTheme(darkTheme = false) {
        FeedsContent(state = PseudoLocaleV110Fixtures.FEEDS_STATE)
    }
}

@Composable
internal fun PseudoSystemStatusScreen() {
    MycorrhizalTheme(darkTheme = false) {
        SystemStatusScreenContent(state = PseudoLocaleV110Fixtures.SYSTEM_STATUS_STATE)
    }
}

@Composable
internal fun PseudoBirthdayFilterScreen() {
    MycorrhizalTheme(darkTheme = false) {
        BirthdayFilterContent(state = PseudoLocaleV110Fixtures.BIRTHDAY_FILTER_STATE)
    }
}

@Composable
internal fun PseudoDeleteAccountScreen() {
    MycorrhizalTheme(darkTheme = false) {
        DeleteAccountContent(state = PseudoLocaleV110Fixtures.DELETE_ACCOUNT_STATE)
    }
}

@Composable
internal fun PseudoSessionsScreen() {
    MycorrhizalTheme(darkTheme = false) {
        SessionsContent(state = PseudoLocaleV110Fixtures.SESSIONS_STATE)
    }
}

@Composable
internal fun PseudoDeviceGrantsScreen() {
    MycorrhizalTheme(darkTheme = false) {
        DeviceGrantsContent(state = PseudoLocaleV110Fixtures.DEVICE_GRANTS_STATE)
    }
}

@Composable
internal fun PseudoSelfContactScreen() {
    MycorrhizalTheme(darkTheme = false) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            AccountSettingsContent(
                state = PseudoLocaleV110Fixtures.ACCOUNT_SETTINGS_STATE,
                selfContactState = PseudoLocaleV110Fixtures.SELF_CONTACT_STATE
            )
        }
    }
}

@Composable
internal fun PseudoDataScreen() {
    MycorrhizalTheme(darkTheme = false) {
        DataContent(state = PseudoLocaleV110Fixtures.DATA_STATE)
    }
}
