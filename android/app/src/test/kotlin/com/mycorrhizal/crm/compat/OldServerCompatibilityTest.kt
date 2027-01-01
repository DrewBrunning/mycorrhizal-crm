package com.mycorrhizal.crm.compat

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.MainViewModel
import com.mycorrhizal.crm.data.compat.DefaultServerCapabilitiesStore
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CachedOccasionEventDao
import com.mycorrhizal.crm.data.local.LocalServerHost
import com.mycorrhizal.crm.data.passkey.PasskeyAvailability
import com.mycorrhizal.crm.data.queue.NetworkStatus
import com.mycorrhizal.crm.data.repository.AppLocale
import com.mycorrhizal.crm.data.repository.AuthRepositoryImpl
import com.mycorrhizal.crm.data.repository.OccasionEventRepositoryImpl
import com.mycorrhizal.crm.data.repository.ServerCompatibilityRepositoryImpl
import com.mycorrhizal.crm.data.session.AppLockController
import com.mycorrhizal.crm.data.session.AppLockState
import com.mycorrhizal.crm.data.session.DataLossGate
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.about.AppBuildInfo
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesInfo
import com.mycorrhizal.crm.domain.repository.AppSettingsRepository
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.AutoLockDelay
import com.mycorrhizal.crm.domain.repository.BiometricEnrollmentStatus
import com.mycorrhizal.crm.domain.repository.LocalAuthCapabilities
import com.mycorrhizal.crm.domain.repository.LocalAuthSettingsRepository
import com.mycorrhizal.crm.domain.repository.OfflineCacheDiagnosticsRepository
import com.mycorrhizal.crm.domain.repository.ServerCompatibilityRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.feature.contacts.ContactDetailEvent
import com.mycorrhizal.crm.feature.contacts.ContactDetailScreen
import com.mycorrhizal.crm.feature.contacts.ContactDetailUiState
import com.mycorrhizal.crm.feature.contacts.ContactDetailViewModel
import com.mycorrhizal.crm.feature.households.HouseholdDetailScreen
import com.mycorrhizal.crm.feature.households.HouseholdDetailUiState
import com.mycorrhizal.crm.feature.households.HouseholdDetailViewModel
import com.mycorrhizal.crm.feature.settings.AccountSettingsContent
import com.mycorrhizal.crm.feature.settings.AppearanceSettingsContent
import com.mycorrhizal.crm.feature.settings.FieldDefinitionFormContent
import com.mycorrhizal.crm.feature.settings.FieldDefinitionFormState
import com.mycorrhizal.crm.feature.settings.SettingsEvent
import com.mycorrhizal.crm.feature.settings.SettingsUiState
import com.mycorrhizal.crm.feature.settings.SettingsViewModel
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.model.network.Address
import com.mycorrhizal.crm.model.network.AddressComponent
import com.mycorrhizal.crm.model.network.Card
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.mycorrhizal.crm.model.network.Household
import com.mycorrhizal.crm.model.network.Name
import com.mycorrhizal.crm.model.network.OccasionEventsResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.BaseUrlInterceptor
import com.mycorrhizal.crm.network.BaseUrlProvider
import com.mycorrhizal.crm.network.NetworkFactory
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.LocalServerCapabilities
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #3714: the end-to-end old-server contract. Each screen's floor already has an isolated
 * test that PROVIDES a version; this one RESOLVES it the way the app does — a fake HTTP server
 * answers `GET /health`, the real [ApiClient] and [ServerCompatibilityRepositoryImpl] read it, the
 * real [MainViewModel] turns it into the session's server version, and that value (not a literal
 * in the test) feeds [LocalServerVersion] under the real screens.
 *
 * The fake is a v1.8.x server in the way that matters: it serves `/health` and answers every other
 * path 404, as a v1.8.x server does for the v1.9.0 routes, and the tests assert the app never even
 * asked for one. The exception is `PATCH /api/v1/users/language` for the issue #3945 language
 * test: the fake rejects Dutch with the real v1.9.0 `INVALID_INPUT` envelope, and that test
 * asserts both the PATCH request and the 400 response. If a screen stops reading the resolved
 * version (a floor dropped, a literal substituted, the wiring from /health to the composition local
 * broken), one of these fails.
 *
 * Runs as a Robolectric unit test: nothing here needs a device, so there is no `androidTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OldServerCompatibilityTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private val requestedPaths = mutableListOf<String>()
    private var healthVersion = "1.8.2"

    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths += request.path.orEmpty()
                return when (request.path) {
                    "/health" -> MockResponse().setResponseCode(HTTP_OK).setBody(
                        """{"status":"healthy","version":"$healthVersion","api_contract_version":"v1","min_client_version":"1.0.0"}"""
                    )

                    "/api/v1/users/language" -> MockResponse()
                        .setResponseCode(HTTP_BAD_REQUEST)
                        .setBody(
                            """
                            {
                              "error": {
                                "code": "INVALID_INPUT",
                                "message": "Unsupported language. Supported: en, de, it, es, fr",
                                "details": {
                                  "field": "language",
                                  "reason": "Unsupported language. Supported: en, de, it, es, fr"
                                },
                                "reason_code": "account_language_unsupported",
                                "reason_params": {"supported": "en, de, it, es, fr"}
                              },
                              "request_id": "req-old-server",
                              "timestamp": "2026-12-17T00:00:00Z"
                            }
                            """.trimIndent()
                        )

                    else -> MockResponse().setResponseCode(HTTP_NOT_FOUND)
                        .setBody("""{"error":"not found"}""")
                }
            }
        }
        start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        AppLocale.languageTag = null
        AppLocale.applyToSystem(ApplicationProvider.getApplicationContext<Context>(), null)
    }

    private class Resolved(val version: AppVersion?, val capabilities: ServerCapabilitiesInfo)

    /** `/health` → ApiClient → repository → MainViewModel: what the app root provides to the tree. */
    private fun resolveAgainstServerReporting(version: String): Resolved {
        healthVersion = version
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(
                BaseUrlInterceptor(BaseUrlProvider { server.url("/").toString().trimEnd('/') })
            )
            .build()
        val sessionManager = mockk<SessionManager> {
            every { observeSession() } returns MutableStateFlow(
                SessionState(serverUrl = server.url("/").toString(), isLoggedIn = false)
            )
            coEvery { activeProfile() } returns null
        }
        val appLock = mockk<AppLockController> {
            every { state } returns MutableStateFlow(AppLockState.Resolving)
        }
        val viewModel = MainViewModel(
            sessionManager,
            appLock,
            ServerCompatibilityRepositoryImpl(ApiClient(okHttp, NetworkFactory.moshi())),
            mockk<AuthRepository>(),
            DefaultServerCapabilitiesStore(),
            mockk<LocalServerHost>(relaxed = true),
            DataLossGate(sessionManager, NetworkStatus { false }),
            DataLossGate(sessionManager, NetworkStatus { false })
        )
        // The capabilities are published after the version, so wait for the set that belongs to
        // this server rather than reading whatever is there once the version appears.
        val capabilities = runBlocking {
            withTimeout(RESOLVE_TIMEOUT_MS) {
                viewModel.serverCapabilities.first {
                    it.serverVersion == AppVersion.parse(version)
                }
            }
        }
        return Resolved(viewModel.serverVersion.value, capabilities)
    }

    private fun setContent(resolved: Resolved, content: @Composable () -> Unit) {
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalServerVersion provides resolved.version,
                LocalServerCapabilities provides resolved.capabilities
            ) {
                MycorrhizalTheme { content() }
            }
        }
    }

    // --- the three v1.9.0 behaviours, against a v1.8.2 server ----------------------------------

    @Test
    fun `a v1_8_2 server resolves from the real health call`() {
        val resolved = resolveAgainstServerReporting("1.8.2")

        assertEquals(AppVersion(1, 8, 2), resolved.version)
        assertEquals(listOf("/health"), requestedPaths)
    }

    @Test
    fun `custom-field edit against a v1_8_2 server says Delete and warns the values go`() {
        val resolved = resolveAgainstServerReporting("1.8.2")

        setContent(resolved) { EditFieldForm() }

        composeTestRule.onNodeWithText("Retire custom field").assertDoesNotExist()
        composeTestRule.onNodeWithText("Delete custom field").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Delete custom field?").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "removes its saved values",
            substring = true
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "saved values are kept",
            substring = true
        ).assertDoesNotExist()
        assertOnlyHealthWasRequested()
    }

    @Test
    fun `contact export against a v1_8_2 server offers vCard but no Markdown`() {
        val resolved = resolveAgainstServerReporting("1.8.2")

        setContent(resolved) { ContactDetail() }
        openExportSubmenu()

        composeTestRule.onNodeWithText("vCard 4.0", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("Share as Markdown").assertDoesNotExist()
        composeTestRule.onNodeWithText("Save as Markdown").assertDoesNotExist()
        assertOnlyHealthWasRequested()
    }

    @Test
    fun `account settings against a v1_8_2 server has no Assistant activity`() {
        val resolved = resolveAgainstServerReporting("1.8.2")

        setContent(resolved) { AccountSettingsContent(state = settingsState()) }

        composeTestRule.onNodeWithText("Assistant Activity").assertDoesNotExist()
        assertOnlyHealthWasRequested()
    }

    @Test
    fun `household detail against a v1_8_2 server hides Apply address to members`() {
        val resolved = resolveAgainstServerReporting("1.8.2")

        setContent(resolved) { HouseholdDetail() }

        composeTestRule.onNodeWithContentDescription(
            "Apply address to members"
        ).assertDoesNotExist()
        assertOnlyHealthWasRequested()
    }

    // --- positive control: the same wiring on v1.9.0 turns the v1.9 behaviour on ---------------

    @Test
    fun `against a v1_9_0 server the custom-field edit screen says Retire`() {
        val resolved = resolveAgainstServerReporting("1.9.0")
        assertEquals(AppVersion(1, 9, 0), resolved.version)

        setContent(resolved) { EditFieldForm() }
        composeTestRule.onNodeWithText("Retire custom field").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Delete custom field").assertDoesNotExist()
    }

    @Test
    fun `against a v1_9_0 server the export submenu offers Markdown`() {
        val resolved = resolveAgainstServerReporting("1.9.0")

        setContent(resolved) { ContactDetail() }
        openExportSubmenu()

        composeTestRule.onNodeWithText("Share as Markdown").assertIsDisplayed()
        composeTestRule.onNodeWithText("Save as Markdown").assertIsDisplayed()
    }

    @Test
    fun `against a v1_9_0 server account settings offers Assistant activity`() {
        val resolved = resolveAgainstServerReporting("1.9.0")

        setContent(resolved) { AccountSettingsContent(state = settingsState()) }

        composeTestRule.onNodeWithText("Assistant Activity").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `against a v1_10_0 server household detail offers Apply address to members`() {
        val resolved = resolveAgainstServerReporting("1.10.0")

        setContent(resolved) { HouseholdDetail() }

        composeTestRule.onNodeWithContentDescription("Apply address to members")
            .assertIsDisplayed()
    }

    @Test
    fun `choosing Dutch against a v1_9_0 server that rejects it still changes the app language`() =
        runBlocking {
            val resolved = resolveAgainstServerReporting("1.9.0")
            assertEquals(AppVersion(1, 9, 0), resolved.version)

            val context = ApplicationProvider.getApplicationContext<Context>()
            AppLocale.languageTag = "en"
            AppLocale.applyToSystem(context, "en")

            val languageResponses = mutableListOf<Pair<String, Int>>()
            val languageResponseSeen = CompletableDeferred<Unit>()
            val okHttp = OkHttpClient.Builder()
                .addInterceptor(
                    BaseUrlInterceptor(BaseUrlProvider { server.url("/").toString().trimEnd('/') })
                )
                .addInterceptor { chain ->
                    val request = chain.request()
                    val response = chain.proceed(request)
                    if (request.url.encodedPath == "/api/v1/users/language") {
                        languageResponses += request.method to response.code
                        languageResponseSeen.complete(Unit)
                    }
                    response
                }
                .build()
            val apiClient = ApiClient(okHttp, NetworkFactory.moshi())
            val sessionFlow = MutableStateFlow(
                SessionState(
                    serverUrl = server.url("/").toString(),
                    isLoggedIn = true,
                    language = "en"
                )
            )
            val sessionManager = mockk<SessionManager> {
                every { observeSession() } returns sessionFlow
                every { sessionGeneration() } returns 0L
            }
            val authRepository = AuthRepositoryImpl(
                apiClient,
                sessionManager,
                mockk(relaxed = true)
            )
            val appSettings = mockk<AppSettingsRepository>()
            every { appSettings.themePreference() } returns
                flowOf(AppSettingsRepository.THEME_SYSTEM)
            every { appSettings.themeId() } returns flowOf(AppSettingsRepository.THEME_ID_DEFAULT)
            coEvery { appSettings.setLanguageOverride(any()) } answers {
                AppLocale.languageTag = firstArg()
            }
            val localAuthSettings = mockk<LocalAuthSettingsRepository>()
            every { localAuthSettings.requireLocalAuth() } returns MutableStateFlow(false)
            every { localAuthSettings.blockScreenshots() } returns MutableStateFlow(false)
            every { localAuthSettings.autoLockDelay() } returns
                MutableStateFlow(AutoLockDelay.DEFAULT)
            every { localAuthSettings.biometricEnrollmentStatus() } returns
                MutableStateFlow(BiometricEnrollmentStatus.UNASKED)
            val serverCompatibility = mockk<ServerCompatibilityRepository>()
            coEvery { serverCompatibility.getServerHealth() } returns
                Result.failure(IllegalStateException("not needed"))
            val viewModel = SettingsViewModel(
                authRepository,
                mockk(relaxed = true),
                mockk(relaxed = true),
                appSettings,
                localAuthSettings,
                mockk<LocalAuthCapabilities> { every { canEnableLocalAuth() } returns true },
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                mockk(relaxed = true),
                PasskeyAvailability { false },
                mockk(relaxed = true),
                mockk(relaxed = true),
                AppBuildInfo("1.10.0", 1, "debug", "obtainium", "com.mycorrhizal.crm"),
                serverCompatibility,
                mockk<OfflineCacheDiagnosticsRepository> {
                    coEvery { stats() } returns emptyList()
                },
                context,
                DataLossGate(mockk<SessionManager>(), NetworkStatus { false })
            )

            setContent(resolved) {
                AppearanceSettingsContent(
                    state = SettingsUiState(session = SessionState(language = "en")),
                    languageInUse = "en",
                    onLanguageChange = viewModel::updateLanguage
                )
            }
            composeTestRule.onNodeWithText("English").performClick()
            composeTestRule.onNodeWithText("Nederlands").performClick()

            withTimeout(RESOLVE_TIMEOUT_MS) {
                viewModel.events.first { it == SettingsEvent.LocaleChanged }
            }
            withTimeout(RESOLVE_TIMEOUT_MS) { languageResponseSeen.await() }

            assertEquals("nl", AppLocale.languageTag)
            assertEquals("nl", AppLocale.systemLanguageTag(context))
            assertEquals(listOf("PATCH" to HTTP_BAD_REQUEST), languageResponses)
            assertTrue(
                "the language endpoint must have been requested, but saw $requestedPaths",
                "/api/v1/users/language" in requestedPaths
            )
        }

    // --- fixtures ---------------------------------------------------------------------------

    @Composable
    private fun EditFieldForm() {
        FieldDefinitionFormContent(
            state = FieldDefinitionFormState(fieldDefinitionId = "d1", label = "Coffee order"),
            onLabelChange = {},
            onKeyChange = {},
            onTypeChange = {},
            onMultiChange = {},
            onMinChange = {},
            onMaxChange = {},
            onMaxLengthChange = {},
            onPatternChange = {},
            onAddEnumValue = {},
            onUpdateEnumValue = { _, _ -> },
            onRemoveEnumValue = {},
            onProjectionModeChange = {},
            onVcardNameChange = {},
            onSensitivityChange = {}
        )
    }

    @Composable
    private fun ContactDetail() {
        val viewModel = mockk<ContactDetailViewModel>(relaxed = true)
        every { viewModel.uiState } returns MutableStateFlow(
            ContactDetailUiState(
                contact = ContactRecordResponse(
                    id = 5,
                    card = Card(name = Name(full = "Dana White"))
                )
            )
        )
        every { viewModel.events } returns MutableStateFlow<ContactDetailEvent?>(null)
        ContactDetailScreen(onBack = {}, viewModel = viewModel)
    }

    @Composable
    private fun HouseholdDetail() {
        val viewModel = mockk<HouseholdDetailViewModel>(relaxed = true)
        every { viewModel.uiState } returns MutableStateFlow(
            HouseholdDetailUiState(
                householdId = "h1",
                household = Household(
                    id = "h1",
                    name = "Home",
                    address = Address(
                        components = listOf(AddressComponent("locality", "Leeds"))
                    )
                ),
                members = emptyList()
            )
        )
        HouseholdDetailScreen(
            onBack = {},
            onNavigateToContact = {},
            viewModel = viewModel
        )
    }

    private fun openExportSubmenu() {
        composeTestRule.onNodeWithContentDescription("Contact actions").performClick()
        composeTestRule.onNodeWithText("Export").performClick()
    }

    private fun settingsState() = SettingsUiState(
        session = SessionState(serverUrl = server.url("/").toString(), username = "alice")
    )

    private fun assertOnlyHealthWasRequested() {
        assertTrue(
            "a v1.8.x server must never be asked for a v1.9.0 route, but saw $requestedPaths",
            requestedPaths.all { it == "/health" }
        )
    }

    private companion object {
        const val HTTP_OK = 200
        const val HTTP_BAD_REQUEST = 400
        const val HTTP_NOT_FOUND = 404
        const val RESOLVE_TIMEOUT_MS = 10_000L
    }

    // ADR 0048: the attendee expansion is an additive query parameter on the existing
    // GET /occasion-events route, so it is gated by hand. Against a v1.9.0 server, the
    // repository must not ask for attendees; the roster is recorded as unavailable.
    @Test
    fun `occasion list against a v1_9_0 server does not ask for the attendees expansion`() =
        runBlocking {
            val resolved = resolveAgainstServerReporting("1.9.0")
            val store = DefaultServerCapabilitiesStore().apply { record(resolved.capabilities) }
            val api = mockk<ApiClient>()
            val dao = mockk<CachedOccasionEventDao>(relaxed = true)
            coEvery {
                api.listOccasionEvents(includeAttendees = false, any(), any())
            } returns Result.success(
                OccasionEventsResponse(occasionEvents = emptyList())
            )
            val repository = OccasionEventRepositoryImpl(
                api,
                dao,
                store,
                Clock.fixed(
                    java.time.Instant.parse("2026-12-20T12:00:00Z"),
                    java.time.ZoneOffset.UTC
                ),
                CacheSessionGuard()
            )

            assertTrue(repository.list().isSuccess)

            coVerify(exactly = 1) { api.listOccasionEvents(includeAttendees = false, any(), any()) }
            coVerify(exactly = 0) { api.listOccasionEvents(includeAttendees = true, any(), any()) }
        }
}
