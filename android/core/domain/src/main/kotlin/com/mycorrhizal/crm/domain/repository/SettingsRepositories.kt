package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.ApiToken
import com.mycorrhizal.crm.model.network.ApiTokenCreateResponse
import com.mycorrhizal.crm.model.network.ApiTokenInput
import com.mycorrhizal.crm.model.network.McpCallDetail
import com.mycorrhizal.crm.model.network.McpCallFilters
import com.mycorrhizal.crm.model.network.McpCallList
import com.mycorrhizal.crm.model.network.NotificationConfig
import com.mycorrhizal.crm.model.network.NotificationConfigInput
import com.mycorrhizal.crm.model.network.NotificationHealth
import com.mycorrhizal.crm.model.network.NotificationReenableRequest
import com.mycorrhizal.crm.model.network.NotificationReenableResult
import com.mycorrhizal.crm.model.network.NotificationTestResult
import com.mycorrhizal.crm.model.network.RevokeAllApiTokensResponse
import com.mycorrhizal.crm.model.network.Webhook
import com.mycorrhizal.crm.model.network.WebhookCreateResponse
import com.mycorrhizal.crm.model.network.WebhookDelivery
import com.mycorrhizal.crm.model.network.WebhookInput
import kotlinx.coroutines.flow.Flow

/**
 * Webhook CRUD + test + delivery history (M25). Mirrors web's
 * `WebhooksSettings.tsx` data model exactly; the secret appears only on
 * create ([WebhookCreateResponse.secret]) and must never be logged or
 * persisted locally beyond that one-shot reveal dialog.
 */
interface WebhookRepository {
    suspend fun list(): Result<List<Webhook>>
    suspend fun create(input: WebhookInput): Result<WebhookCreateResponse>
    suspend fun update(id: Int, input: WebhookInput): Result<Webhook>
    suspend fun delete(id: Int): Result<Unit>
    suspend fun test(id: Int): Result<WebhookDelivery>
    suspend fun deliveries(id: Int): Result<List<WebhookDelivery>>
}

/**
 * API token lifecycle (issue #413's Android follow-up, #573): list, create,
 * revoke a single token, revoke every standing token at once, and rotate
 * (revoke + reissue under the same name/scope). Mirrors web's
 * `frontend/src/api/apiTokens.ts` exactly; the plaintext appears only on
 * [create] and [rotate] and must never be logged or persisted locally beyond
 * the one-shot reveal dialog.
 */
interface ApiTokenRepository {
    suspend fun list(): Result<List<ApiToken>>
    suspend fun create(input: ApiTokenInput): Result<ApiTokenCreateResponse>
    suspend fun revoke(id: Int): Result<Unit>
    suspend fun revokeAll(): Result<RevokeAllApiTokensResponse>
    suspend fun rotate(id: Int): Result<ApiTokenCreateResponse>
}

/**
 * Per-user ntfy/Gotify notification-channel config + per-channel test (M25).
 * [NotificationConfigInput.gotifyToken] is write-only — the stored token is
 * never returned, only [NotificationConfig.gotifyHasToken].
 */
interface NotificationSettingsRepository {
    suspend fun config(): Result<NotificationConfig>
    suspend fun save(input: NotificationConfigInput): Result<NotificationConfig>
    suspend fun test(channel: String): Result<NotificationTestResult>

    /** Per-channel delivery health (#3157). Fails on a server that predates it. */
    suspend fun health(): Result<NotificationHealth>

    /** Clear a channel's (or one push device's) failure state and send a test. */
    suspend fun reenable(request: NotificationReenableRequest): Result<NotificationReenableResult>
}

/**
 * Device-side app settings that have no server endpoint (M25): the theme
 * choice and the locale override that drives string resolution. Theme values
 * are `system` | `light` | `dark`. The language override stores the user's
 * chosen language tag so the Activity's base context can resolve `values-XX`
 * resources even before any server round-trip (see [currentLanguageOverride]).
 */
interface AppSettingsRepository {
    companion object {
        const val THEME_SYSTEM = "system"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"

        /**
         * The default colour theme id — must equal `DEFAULT_THEME_ID` in the generated
         * `GeneratedThemes.kt` (assets/themes/mycorrhizal.json); `ThemeTest` pins that. This
         * module cannot see the generated palettes, so an id that no longer exists is resolved
         * to the default where the palettes are visible (`resolveThemeId` in core:ui).
         */
        const val THEME_ID_DEFAULT = "mycorrhizal"

        /** Contact-list sort keys (issue #1762), persisted across launches. */
        const val CONTACT_SORT_NAME = "name"
        const val CONTACT_SORT_RECENTLY_CONTACTED = "updated_at"
        const val CONTACT_SORT_RECENTLY_ADDED = "created_at"
    }

    /** Theme choice (`system` default) — recomposition-driven, so MainActivity can react live. */
    fun themePreference(): Flow<String>
    suspend fun setThemePreference(preference: String)

    /** Which colour theme (assets/themes/<id>.json) is active; orthogonal to [themePreference]'s light/dark choice. */
    fun themeId(): Flow<String>
    suspend fun setThemeId(themeId: String)

    /** Synchronous read of the theme id for the very first frame. */
    fun currentThemeId(): String

    /**
     * True once the user has made a colour-theme choice (any [setThemeId] call, even for the
     * default). Until then the theme may follow the system contrast level (#3111).
     */
    fun themeIdChosen(): Flow<Boolean>

    /** Synchronous read of [themeIdChosen] for the very first frame. */
    fun currentThemeIdChosen(): Boolean

    /** The locally-stored UI language tag (`en`/`de`/…) or null to follow the device. */
    fun languageOverride(): Flow<String?>
    suspend fun setLanguageOverride(languageTag: String?)

    /** Synchronous read of the theme for the very first frame (before the Flow emits). */
    fun currentThemePreference(): String

    /**
     * The contact list's chosen sort (issue #1762), `name` by default. Persisted
     * so the choice survives a restart; the list screen re-reads it on open.
     */
    fun contactSortPreference(): Flow<String>
    suspend fun setContactSortPreference(preference: String)
}

/**
 * Read-only MCP call history ("assistant activity", #3351/#3354) backed by `GET /mcp-calls`.
 * Owner-scoped server-side; only masked summaries exist, so nothing here can leak a value.
 */
interface McpCallRepository {
    suspend fun list(filters: McpCallFilters): Result<McpCallList>
    suspend fun get(id: Int): Result<McpCallDetail>
}
