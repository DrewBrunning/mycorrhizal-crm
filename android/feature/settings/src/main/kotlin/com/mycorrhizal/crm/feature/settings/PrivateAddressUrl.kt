package com.mycorrhizal.crm.feature.settings

// An authority that holds whitespace does not match: it is not a web address.
private val webAuthority = Regex("""^https?://([^/?#\\\s]*)(?:[/?#\\]|$)""")
private val privateIpv4Prefix = Regex("""^(127\.|10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)""")
private val loopbackHosts = setOf("localhost", "::1", "0.0.0.0")

/**
 * Mirror of web's `isPrivateAddressURL` (`NotificationSettings.tsx`): the common private and
 * loopback targets that `WEBHOOK_BLOCK_PRIVATE_URLS` would block. Advisory only; the server's
 * dialer is the real guard.
 */
internal fun isPrivateAddressUrl(raw: String): Boolean {
    val host = webHost(raw.trim().lowercase()) ?: return false
    return host in loopbackHosts ||
        host.endsWith(".localhost") ||
        privateIpv4Prefix.containsMatchIn(host)
}

/** The host of an http(s) address without port, user info or IPv6 brackets; null otherwise. */
private fun webHost(url: String): String? {
    val hostAndPort = webAuthority.find(url)?.groupValues?.get(1)?.substringAfterLast('@')
    return when {
        hostAndPort == null -> null
        !hostAndPort.startsWith("[") -> hostAndPort.substringBefore(':')
        ']' in hostAndPort -> hostAndPort.substring(1).substringBefore(']')
        else -> null
    }
}
