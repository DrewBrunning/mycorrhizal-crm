package com.mycorrhizal.crm.feature.settings

/**
 * Issue #3896: web's short device description (`frontend/src/utils/userAgent.ts`), ported so the
 * Android active-session rows read the same as the web card's rows. Deliberately small — a handful
 * of browser and platform tokens, no user-agent database. [label] is "" when nothing is recognised,
 * so the caller can show its own translated "Unknown device" fallback.
 */
internal data class UserAgentDescription(
    val browser: String,
    val platform: String,
    val label: String
)

internal fun describeUserAgent(userAgent: String): UserAgentDescription {
    val browserToken = when {
        userAgent.contains("CriOS/") -> "Chrome" to "CriOS/"
        userAgent.contains("FxiOS/") -> "Firefox" to "FxiOS/"
        userAgent.contains("EdgiOS/") -> "Edge" to "EdgiOS/"
        userAgent.contains("Edg/") -> "Edge" to "Edg/"
        userAgent.contains("OPR/") -> "Opera" to "OPR/"
        userAgent.contains("SamsungBrowser/") -> "Samsung Internet" to "SamsungBrowser/"
        userAgent.contains("Firefox/") -> "Firefox" to "Firefox/"
        userAgent.contains("Chrome/") -> "Chrome" to "Chrome/"
        userAgent.contains("Safari/") -> "Safari" to "Version/"
        else -> null
    }
    val browser = browserToken?.let { (name, token) ->
        val version = majorVersionAfter(userAgent, token)
        if (version.isEmpty()) name else "$name $version"
    }.orEmpty()

    val platform = when {
        userAgent.contains("Windows") -> "Windows"
        userAgent.contains("iPhone") -> "iPhone"
        userAgent.contains("iPad") -> "iPad"
        userAgent.contains("Android") -> "Android"
        userAgent.contains("CrOS") -> "Chrome OS"
        userAgent.contains("Mac OS X") || userAgent.contains("Macintosh") -> "macOS"
        userAgent.contains("Linux") -> "Linux"
        else -> ""
    }

    val label = when {
        browser.isNotEmpty() && platform.isNotEmpty() -> "$browser on $platform"
        browser.isNotEmpty() -> browser
        else -> platform
    }
    return UserAgentDescription(browser, platform, label)
}

internal fun formatUserAgent(userAgent: String): String = describeUserAgent(userAgent).label

private fun majorVersionAfter(userAgent: String, token: String): String {
    val index = userAgent.indexOf(token)
    if (index < 0) return ""
    val match = Regex("""^\d+""").find(userAgent.substring(index + token.length))
    return match?.value.orEmpty()
}
