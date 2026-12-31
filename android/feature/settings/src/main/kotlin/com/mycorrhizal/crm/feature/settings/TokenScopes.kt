package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.model.network.API_TOKEN_PRESET_SCOPES
import com.mycorrhizal.crm.ui.R

private const val CARDDAV = "carddav"
private const val CALDAV = "caldav"
private const val API_READ = "api:read"
private const val API_WRITE = "api:write"
private const val FULL = "full"

/**
 * What a token grants: explicit `scopes` win; an older server sends only the legacy `scope`, read
 * as the web app reads it. Empty when neither says (a `custom` token without `scopes`).
 */
fun effectiveTokenScopes(scopes: List<String>?, legacyScope: String): List<String> =
    scopes?.takeIf { it.isNotEmpty() } ?: when (legacyScope) {
        CARDDAV -> listOf(CARDDAV, CALDAV)
        FULL -> API_TOKEN_PRESET_SCOPES.getValue(FULL)
        else -> emptyList()
    }

/** The scopes to list: as on the web, a token that can write is not also called read only. */
fun displayedTokenScopes(scopes: List<String>): List<String> =
    if (API_WRITE in scopes) scopes - API_READ else scopes

/** Null for a scope this app does not know, which is then shown as the server names it. */
fun tokenScopeLabelRes(scope: String): Int? = when (scope) {
    CARDDAV -> R.string.settings_api_tokens_label_carddav
    CALDAV -> R.string.settings_api_tokens_scope_calendar
    API_READ -> R.string.settings_api_tokens_label_api_read
    API_WRITE -> R.string.settings_api_tokens_scope_api
    "mcp" -> R.string.settings_api_tokens_label_mcp
    else -> null
}

/** CardDAV/CalDAV-only tokens are the ones that may be created without an expiry. */
fun isDavOnly(scopes: List<String>): Boolean =
    scopes.isNotEmpty() && scopes.all { it == CARDDAV || it == CALDAV }

/** The DAV endpoints a token with [scopes] can use, as (label, address) pairs. */
fun davAddresses(serverUrl: String?, scopes: List<String>): List<Pair<Int, String>> {
    val server = serverUrl?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: return emptyList()
    return listOfNotNull(
        (R.string.settings_api_tokens_carddav_url_label to "$server/carddav/")
            .takeIf { CARDDAV in scopes },
        (R.string.settings_api_tokens_caldav_url_label to "$server/caldav/")
            .takeIf { CALDAV in scopes }
    )
}

/** Whether a token with [scopes] is something a DAV client signs in with. */
fun usesDav(scopes: List<String>): Boolean = CARDDAV in scopes || CALDAV in scopes
