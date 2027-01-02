package com.mycorrhizal.crm.model.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/*
 * M25 settings-surface DTOs: user profile prefs (language/date-format/
 * password), webhooks, and ntfy/Gotify notification channels. Mirrors
 * `backend/models/dtos.go` and `backend/models/notification.go` by hand —
 * there is no dynamic type-list endpoint anywhere in this codebase
 * (`/CLAUDE.md` frontend trap #4), so the channel enum and webhook event
 * list below are hand-mirrored and must be kept in sync if the backend ever
 * changes them.
 */

/** PATCH /users/language request body — `{ language: "en" }`. */
@JsonClass(generateAdapter = true)
data class UpdateLanguageRequest(val language: String)

/** PATCH /users/date-format request body — `{ date_format: "eu" }`. */
@JsonClass(generateAdapter = true)
data class UpdateDateFormatRequest(@Json(name = "date_format") val dateFormat: String)

/** PATCH /users/time-format request body — `{ time_format: "24h" }`. */
@JsonClass(generateAdapter = true)
data class UpdateTimeFormatRequest(@Json(name = "time_format") val timeFormat: String)

/** POST /users/change-password request body. */
@JsonClass(generateAdapter = true)
data class ChangePasswordRequest(
    @Json(name = "current_password") val currentPassword: String,
    @Json(name = "new_password") val newPassword: String
)

/**
 * PATCH /users/me/self-contact request body (T90, issue #831 Android parity
 * with web's Mark as Me / Unmark as Me). A null [vcardUid] clears the
 * pointer — Moshi omits a null field rather than writing `"vcard_uid":null`
 * (its default `serializeNulls` is off), and the backend's non-pointer
 * `SelfContactInput.VCardUID` treats an absent key the same as an empty
 * string, so both land on the same "clear" outcome.
 */
@JsonClass(generateAdapter = true)
data class SelfContactRequest(@Json(name = "vcard_uid") val vcardUid: String?)

/**
 * Generic `{ message: "…" }` envelope used by the PATCH/POST user endpoints. It is
 * also the shape of the flat account-lockout 429 (`{ error, message, retry_after,
 * retry_after_at }`), which since issue #2101 additionally carries a top-level
 * `reason_code` / `reason_params` (ADR 0038) that ApiClient resolves like the
 * error envelope's. The flat shape is deprecated for removal in v2.0.0
 * (issues #2107, #2108); [retryAfter] is its top-level `retry_after`, which
 * ApiClient uses when the reason carries no `retry_after` param.
 */
@JsonClass(generateAdapter = true)
data class MessageResponse(
    val message: String? = null,
    @Json(name = "reason_code") val reasonCode: String? = null,
    @Json(name = "reason_params") val reasonParams: Map<String, Any?>? = null,
    @Json(name = "retry_after") val retryAfter: Double? = null
)

/**
 * PATCH /users/enabled-contact-fields request body (issue #832, web parity with
 * `frontend/src/api/users.ts`'s `updateEnabledContactFields`). Always a concrete
 * (possibly empty) list — Android never sends `fields: null`, since null is
 * reserved for "never configured, apply client defaults" and is only ever
 * something the server returns, never something a client explicitly requests.
 */
@JsonClass(generateAdapter = true)
data class EnabledContactFieldsInput(val fields: List<String>)

/**
 * GET /users/enabled-contact-fields response, and the shape of the same field
 * on the PATCH 200 body (Moshi ignores the PATCH response's extra `message`
 * key, same as every other endpoint here). Null means the user has never
 * configured this — see `ContactFieldKey.resolveEnabledFields`, which callers
 * must run this through rather than treating null/empty the same way.
 */
@JsonClass(generateAdapter = true)
data class EnabledContactFieldsResponse(
    @Json(name = "enabled_contact_fields") val enabledContactFields: List<String>? = null,
    /** Issue #1997: the account-wide hide-empty default (additive on the same GET). */
    @Json(name = "hide_empty_fields") val hideEmptyFields: Boolean = false
)

/**
 * GET /users/favorite-countries response (#3206): the account's ordered ISO 3166-1 alpha-2
 * favourite countries, listed first in the address country picker (#3205). Display only.
 */
@JsonClass(generateAdapter = true)
data class FavoriteCountriesResponse(
    @Json(name = "favorite_countries") val favoriteCountries: List<String> = emptyList()
)

/** PATCH /users/hide-empty-fields request body (issue #1997). */
@JsonClass(generateAdapter = true)
data class HideEmptyFieldsInput(@Json(name = "hide_empty_fields") val hideEmptyFields: Boolean)

/** PATCH /users/hide-empty-fields response. */
@JsonClass(generateAdapter = true)
data class HideEmptyFieldsResponse(
    val message: String? = null,
    @Json(name = "hide_empty_fields") val hideEmptyFields: Boolean = false
)

/** PATCH /users/dav-password-policy request body (issue #3895, backend #2010). */
@JsonClass(generateAdapter = true)
data class DavPasswordPolicyInput(@Json(name = "allow") val allow: Boolean)

/** PATCH /users/dav-password-policy response — the stored policy value. */
@JsonClass(generateAdapter = true)
data class DavPasswordPolicyResponse(
    val message: String? = null,
    @Json(name = "allow_dav_password") val allowDavPassword: Boolean = false
)

/** Notification-channel test endpoints accept `ntfy | gotify | push` — never `email`. */
val ALL_TEST_CHANNELS: List<String> = listOf("ntfy", "gotify", "push")

/**
 * GET/PUT /notifications/config response — the full per-user notification
 * setup. [gotifyToken] is write-only: the API returns only [gotifyHasToken],
 * never the token itself.
 */
@JsonClass(generateAdapter = true)
data class NotificationConfig(
    @Json(name = "ntfy_url") val ntfyUrl: String = "",
    @Json(name = "ntfy_topic") val ntfyTopic: String = "",
    @Json(name = "ntfy_has_token") val ntfyHasToken: Boolean = false,
    @Json(name = "gotify_url") val gotifyUrl: String = "",
    @Json(name = "gotify_has_token") val gotifyHasToken: Boolean = false,
    @Json(name = "notify_ntfy") val notifyNtfy: Boolean = false,
    @Json(name = "notify_gotify") val notifyGotify: Boolean = false,
    @Json(name = "notify_push") val notifyPush: Boolean = false,
    @Json(name = "vapid_public_key") val vapidPublicKey: String = ""
)

/**
 * PUT /notifications/config request body — every field optional. Null values
 * are omitted from the JSON (Moshi's default), so an omitted field keeps its
 * stored value server-side; [gotifyToken] empty/null also keeps the stored
 * token. `notify_push` is the account-wide push switch: it gates reminder
 * pushes to browsers and mobile devices alike.
 */
@JsonClass(generateAdapter = true)
data class NotificationConfigInput(
    @Json(name = "ntfy_url") val ntfyUrl: String? = null,
    @Json(name = "ntfy_topic") val ntfyTopic: String? = null,
    @Json(name = "ntfy_token") val ntfyToken: String? = null,
    @Json(name = "clear_ntfy_token") val clearNtfyToken: Boolean? = null,
    @Json(name = "gotify_url") val gotifyUrl: String? = null,
    @Json(name = "gotify_token") val gotifyToken: String? = null,
    @Json(name = "notify_ntfy") val notifyNtfy: Boolean? = null,
    @Json(name = "notify_gotify") val notifyGotify: Boolean? = null,
    @Json(name = "notify_push") val notifyPush: Boolean? = null
)

/** POST /notifications/config/test request body. */
@JsonClass(generateAdapter = true)
data class NotificationTestChannelRequest(val channel: String)

/**
 * POST /notifications/config/test response. A diagnosed failure (unconfigured
 * channel, unreachable server, SSRF-blocked URL) is still an HTTP 200 with
 * `ok:false` carrying the health-row [reason] class and [reasonParams] (issue
 * #3737); clients translate it. Only transport/parse errors surface as
 * Result.failure. The deprecated raw-text `error` field from pre-1.9 servers
 * is ignored.
 */
@JsonClass(generateAdapter = true)
data class NotificationTestResult(
    val ok: Boolean = false,
    val reason: String? = null,
    @Json(name = "reason_params") val reasonParams: NotificationReasonParams? = null
)

/*
 * Per-user delivery health (issue #3157 / #3359). Every field has a default and
 * `devices` is optional, so a payload from an older or newer server still
 * parses. The state strings and reason classes mirror the backend's
 * services.ChannelState* / FailureReason* constants (client-mirror rule): an
 * unknown value is treated as "ok" / the generic reason by the UI, never a
 * crash. The server returns counters and reason classes only — never a token,
 * endpoint or message body.
 */
const val HEALTH_STATE_OK = "ok"
const val HEALTH_STATE_FAILING = "failing"
const val HEALTH_STATE_DISABLED = "disabled"

/** Push device kinds a re-enable can target: a browser subscription, FCM or APNs device. */
const val HEALTH_DEVICE_WEB = "web"
const val HEALTH_DEVICE_FCM = "fcm"
const val HEALTH_DEVICE_APNS = "apns"

/** HTTP status of the last rejection, when the failure was an HTTP one. */
@JsonClass(generateAdapter = true)
data class NotificationReasonParams(val status: Int? = null)

@JsonClass(generateAdapter = true)
data class NotificationDeviceHealth(
    val kind: String = HEALTH_DEVICE_WEB,
    val id: Int = 0,
    val label: String = "",
    val state: String = HEALTH_STATE_OK,
    @Json(name = "consecutive_failures") val consecutiveFailures: Int = 0,
    @Json(name = "last_success_at") val lastSuccessAt: String? = null,
    @Json(name = "last_failure_at") val lastFailureAt: String? = null,
    val reason: String = "",
    @Json(name = "reason_params") val reasonParams: NotificationReasonParams? = null,
    @Json(name = "disabled_at") val disabledAt: String? = null
)

@JsonClass(generateAdapter = true)
data class NotificationChannelHealth(
    val channel: String = "",
    val enabled: Boolean = false,
    val state: String = HEALTH_STATE_OK,
    @Json(name = "consecutive_failures") val consecutiveFailures: Int = 0,
    @Json(name = "last_success_at") val lastSuccessAt: String? = null,
    @Json(name = "last_failure_at") val lastFailureAt: String? = null,
    val reason: String = "",
    @Json(name = "reason_params") val reasonParams: NotificationReasonParams? = null,
    @Json(name = "disabled_at") val disabledAt: String? = null,
    @Json(name = "only_enabled_channel") val onlyEnabledChannel: Boolean = false,
    val devices: List<NotificationDeviceHealth> = emptyList()
)

/** GET /notifications/health. */
@JsonClass(generateAdapter = true)
data class NotificationHealth(
    @Json(name = "auto_disable_enabled") val autoDisableEnabled: Boolean = false,
    @Json(name = "failing_threshold") val failingThreshold: Int = 3,
    @Json(name = "disable_threshold") val disableThreshold: Int = 10,
    val channels: List<NotificationChannelHealth> = emptyList()
)

/** POST /notifications/health/reenable request; the target is for one push device. */
@JsonClass(generateAdapter = true)
data class NotificationReenableRequest(
    val channel: String,
    @Json(name = "target_kind") val targetKind: String? = null,
    @Json(name = "target_id") val targetId: Int? = null
)

/**
 * Re-enable response: a failed test is HTTP 200 with `ok:false`, the
 * health-row [reason]/[reasonParams] class (issue #3737), and `health` is the
 * refreshed view.
 */
@JsonClass(generateAdapter = true)
data class NotificationReenableResult(
    val ok: Boolean = false,
    val reason: String? = null,
    @Json(name = "reason_params") val reasonParams: NotificationReasonParams? = null,
    val health: NotificationHealth? = null
)

/** A single webhook — the `GET/PUT /webhooks` response shape (never contains a secret). */
@JsonClass(generateAdapter = true)
data class Webhook(
    val id: Int = 0,
    val name: String = "",
    val url: String = "",
    val events: List<String> = emptyList(),
    @Json(name = "is_active") val isActive: Boolean = false,
    @Json(name = "created_at") val createdAt: String? = null,
    // Null follows the server default: full fidelity in v1.x, filtered from
    // v2.0.0 (issue #2888).
    @Json(name = "include_sensitive") val includeSensitive: Boolean? = null,
    /** Rollup of the latest delivery; null from a server that does not send it. */
    @Json(name = "delivery_health") val deliveryHealth: WebhookDeliveryHealth? = null
)

/** The latest delivery of a webhook (backend `WebhookDeliveryHealth`). */
@JsonClass(generateAdapter = true)
data class WebhookDeliveryHealth(
    @Json(name = "last_delivery_at") val lastDeliveryAt: String? = null,
    @Json(name = "last_status_code") val lastStatusCode: Int? = null,
    @Json(name = "last_error") val lastError: String? = null,
    @Json(name = "failed_permanently") val failedPermanently: Boolean? = null,
    @Json(name = "terminal_reason") val terminalReason: String? = null,
    val retrying: Boolean? = null
)

/** POST /webhooks request/response body. [isActive] is a non-pointer bool server-side — always send it. */
@JsonClass(generateAdapter = true)
data class WebhookInput(
    val name: String,
    val url: String,
    val events: List<String>,
    @Json(name = "is_active") val isActive: Boolean,
    // Omit/null to follow the server default; true/false pins the choice.
    @Json(name = "include_sensitive") val includeSensitive: Boolean? = null
)

/** POST /webhooks (201) response — the only response that carries the plaintext [secret]. */
@JsonClass(generateAdapter = true)
data class WebhookCreateResponse(
    val id: Int = 0,
    val name: String = "",
    val url: String = "",
    val events: List<String> = emptyList(),
    @Json(name = "is_active") val isActive: Boolean = false,
    @Json(name = "created_at") val createdAt: String? = null,
    @Json(name = "include_sensitive") val includeSensitive: Boolean? = null,
    val secret: String? = null
)

/** A single webhook delivery record (test or event-triggered). */
@JsonClass(generateAdapter = true)
data class WebhookDelivery(
    val id: Int = 0,
    @Json(name = "webhook_id") val webhookId: Int = 0,
    @Json(name = "event_type") val eventType: String = "",
    @Json(name = "status_code") val statusCode: Int? = null,
    val error: String? = null,
    val attempts: Int = 0,
    @Json(name = "next_retry_at") val nextRetryAt: String? = null,
    @Json(name = "created_at") val createdAt: String? = null,
    /** The server will not retry; null from a server that does not send it. */
    @Json(name = "failed_permanently") val failedPermanently: Boolean? = null,
    @Json(name = "terminal_reason") val terminalReason: String? = null
)

/** GET /webhooks — `{ webhooks: [...] }`. */
@JsonClass(generateAdapter = true)
data class WebhooksResponse(val webhooks: List<Webhook> = emptyList())

/** GET /webhooks/:id/deliveries — `{ deliveries: [...] }`, most recent 50. */
@JsonClass(generateAdapter = true)
data class WebhookDeliveriesResponse(val deliveries: List<WebhookDelivery> = emptyList())

/** POST /webhooks/:id/test — `{ delivery: {...} }`. */
@JsonClass(generateAdapter = true)
data class WebhookTestResponse(val delivery: WebhookDelivery? = null)

/**
 * API token lifecycle (issue #413's Android follow-up, #573). Mirrors web's
 * `frontend/src/api/apiTokens.ts` data model exactly. A token's plaintext is
 * only ever present on [ApiTokenCreateResponse] (create and rotate) — never
 * on the plain list/detail [ApiToken] shape, and never logged or persisted
 * beyond the one-shot reveal dialog.
 *
 * Create-dialog presets; each maps to the explicit scope set sent to the backend.
 */
val API_TOKEN_PRESETS: List<String> = listOf("full", "contacts", "calendar", "both", "api", "mcp")

val API_TOKEN_PRESET_SCOPES: Map<String, List<String>> = mapOf(
    "full" to listOf("carddav", "caldav", "api:read", "api:write", "mcp"),
    "contacts" to listOf("carddav"),
    "calendar" to listOf("caldav"),
    "both" to listOf("carddav", "caldav"),
    "api" to listOf("api:read", "api:write"),
    "mcp" to listOf("mcp")
)

/**
 * The only two values the pre-1.5.1 legacy `scope` field can express (issue #2887). Used when the
 * connected server predates the `scopes` field: sending `scopes` there is ignored and silently
 * creates a full-access token.
 */
val LEGACY_TOKEN_PRESET_SCOPES: Map<String, String> = mapOf(
    "full" to "full",
    "contacts" to "carddav"
)

/** Selectable lifetimes; the backend caps this at 365 days ([MAX_API_TOKEN_EXPIRY_DAYS]). */
val API_TOKEN_EXPIRY_OPTIONS: List<Int> = listOf(30, 60, 90, 180, 365)

const val DEFAULT_API_TOKEN_EXPIRY_DAYS = 90
const val DEFAULT_API_TOKEN_SCOPE = "full"

/** GET/POST /api-tokens response for a token — never contains the hash or plaintext. */
@JsonClass(generateAdapter = true)
data class ApiToken(
    val id: Int = 0,
    val name: String = "",
    @Json(name = "created_at") val createdAt: String? = null,
    @Json(name = "last_used_at") val lastUsedAt: String? = null,
    @Json(name = "revoked_at") val revokedAt: String? = null,
    /** Null only for tokens created before expiry was introduced. */
    @Json(name = "expires_at") val expiresAt: String? = null,
    val scope: String = DEFAULT_API_TOKEN_SCOPE,
    /** Explicit scopes (v1.5.1+); null from an older server, where [scope] is the only signal. */
    val scopes: List<String>? = null
)

/** POST /api-tokens request body. [expiresInDays]/[scope] omitted apply the backend defaults. */
@JsonClass(generateAdapter = true)
data class ApiTokenInput(
    val name: String,
    @Json(name = "expires_in_days") val expiresInDays: Int? = null,
    val scope: String? = null,
    val scopes: List<String>? = null,
    /** CardDAV/CalDAV-only tokens; the server refuses it together with [expiresInDays]. */
    @Json(name = "never_expires") val neverExpires: Boolean? = null
)

/**
 * POST /api-tokens (201) and POST /api-tokens/:id/rotate (201) response — the
 * only responses that carry the plaintext [token], shown exactly once.
 */
@JsonClass(generateAdapter = true)
data class ApiTokenCreateResponse(
    val id: Int = 0,
    val name: String = "",
    @Json(name = "created_at") val createdAt: String? = null,
    @Json(name = "last_used_at") val lastUsedAt: String? = null,
    @Json(name = "revoked_at") val revokedAt: String? = null,
    @Json(name = "expires_at") val expiresAt: String? = null,
    val scope: String = DEFAULT_API_TOKEN_SCOPE,
    val scopes: List<String>? = null,
    val token: String? = null
)

/** GET /api-tokens — `{ tokens: [...] }`. */
@JsonClass(generateAdapter = true)
data class ApiTokensResponse(val tokens: List<ApiToken> = emptyList())

/** POST /api-tokens/revoke-all — `{ revoked: N }`, the count of tokens actually revoked. */
@JsonClass(generateAdapter = true)
data class RevokeAllApiTokensResponse(val revoked: Int = 0)
