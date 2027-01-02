package com.mycorrhizal.crm.feature.settings.screenshot

import com.mycorrhizal.crm.domain.about.AppBuildInfo
import com.mycorrhizal.crm.domain.repository.DeviceGrantSummary
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.domain.repository.UnsentSummary
import com.mycorrhizal.crm.feature.settings.BirthdayFilterUiState
import com.mycorrhizal.crm.feature.settings.CalendarSyncUiState
import com.mycorrhizal.crm.feature.settings.CardDavSyncScopeUiState
import com.mycorrhizal.crm.feature.settings.DataUiState
import com.mycorrhizal.crm.feature.settings.DeleteAccountUiState
import com.mycorrhizal.crm.feature.settings.DeviceGrantsUiState
import com.mycorrhizal.crm.feature.settings.FeedsUiState
import com.mycorrhizal.crm.feature.settings.SelfContactUiState
import com.mycorrhizal.crm.feature.settings.SessionsUiState
import com.mycorrhizal.crm.feature.settings.SettingsUiState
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
import com.mycorrhizal.crm.network.ApiError
import java.io.IOException

/**
 * Issue #4462: deterministic, hand-built fixtures for the v1.10 settings
 * visual-regression goldens — no ViewModel, Hilt, network, clock or generated
 * IDs.
 */
internal object V110SettingsScreenshotFixtures {

    val NETWORK_ERROR: ApiError = ApiError.Network(IOException("offline"))

    private val SAMPLE_CIRCLES = listOf(
        Circle(id = "c-friends", name = "Friends", color = "green"),
        Circle(id = "c-family", name = "Family", color = "blue"),
        Circle(id = "c-work", name = "Work", color = "purple")
    )

    val CARDDAV_SCOPE_LOADED = CardDavSyncScopeUiState(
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

    val CARDDAV_SCOPE_ERROR = CardDavSyncScopeUiState(
        isLoading = false,
        loadError = NETWORK_ERROR
    )

    val CARDDAV_SCOPE_EMPTY = CardDavSyncScopeUiState(
        mode = "include",
        circles = emptyList(),
        isLoading = false
    )

    val CONTACT_SYNC_LOADED = CalendarSyncUiState(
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

    val CONTACT_SYNC_ERROR = CalendarSyncUiState(
        isLoading = false,
        calendarListFailed = true,
        contactListFailed = true,
        error = NETWORK_ERROR
    )

    val CONTACT_SYNC_EMPTY = CalendarSyncUiState(
        isLoading = false
    )

    val FEEDS_LOADED = FeedsUiState(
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

    val FEEDS_ERROR = FeedsUiState(
        feeds = emptyList(),
        isLoading = false,
        loadError = NETWORK_ERROR
    )

    val FEEDS_EMPTY = FeedsUiState(
        feeds = emptyList(),
        hasLoaded = true,
        isLoading = false
    )

    private val CHECK_OK = HealthCheckDetail(status = "ok", reason = null)

    val SYSTEM_STATUS_LOADED = SystemStatusUiState(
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

    val SYSTEM_STATUS_ERROR = SystemStatusUiState(
        status = null,
        isLoading = false,
        error = NETWORK_ERROR
    )

    val BIRTHDAY_FILTER_LOADED = BirthdayFilterUiState(
        mode = "include",
        selectedIds = setOf("c-friends", "c-family"),
        circles = SAMPLE_CIRCLES,
        canSave = true,
        isLoading = false
    )

    val BIRTHDAY_FILTER_ERROR = BirthdayFilterUiState(
        isLoading = false,
        loadError = NETWORK_ERROR
    )

    val BIRTHDAY_FILTER_EMPTY = BirthdayFilterUiState(
        mode = "include",
        circles = emptyList(),
        isLoading = false
    )

    val DELETE_ACCOUNT_LOADED = DeleteAccountUiState(
        isLoading = false,
        needsCode = true,
        authenticatorApp = true,
        canProveWithPasskey = true
    )

    val DELETE_ACCOUNT_ERROR = DeleteAccountUiState(
        isLoading = false,
        statusFailed = true,
        error = NETWORK_ERROR
    )

    val SESSIONS_LOADED = SessionsUiState(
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

    val SESSIONS_ERROR = SessionsUiState(
        sessions = emptyList(),
        isLoading = false,
        loadError = NETWORK_ERROR
    )

    val SESSIONS_EMPTY = SessionsUiState(
        sessions = emptyList(),
        isLoading = false
    )

    val DEVICE_GRANTS_LOADED = DeviceGrantsUiState(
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

    val DEVICE_GRANTS_ERROR = DeviceGrantsUiState(
        devices = emptyList(),
        isLoading = false,
        error = NETWORK_ERROR
    )

    val DEVICE_GRANTS_EMPTY = DeviceGrantsUiState(
        devices = emptyList(),
        isLoading = false
    )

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

    val SELF_CONTACT_LOADED = SelfContactUiState(
        isSet = true,
        contact = ContactSummary(
            id = 7,
            firstname = "Ada",
            lastname = "Lovelace",
            fn = "Ada Lovelace"
        ),
        isLoading = false
    )

    val SELF_CONTACT_ERROR = SelfContactUiState(
        isSet = true,
        isLoading = false,
        error = NETWORK_ERROR
    )

    val SELF_CONTACT_EMPTY = SelfContactUiState(
        isSet = false,
        isLoading = false
    )

    val DATA_WITH_UNSENT = DataUiState(
        unsent = UnsentSummary(unsent = 3, losses = 1, unseenLosses = 1)
    )

    val DATA_WITHOUT_UNSENT = DataUiState(
        unsent = null
    )
}
