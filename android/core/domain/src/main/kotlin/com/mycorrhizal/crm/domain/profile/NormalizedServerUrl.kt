package com.mycorrhizal.crm.domain.profile

import java.net.URI

/**
 * Issue #4316: the form in which two addresses are compared to decide whether kept
 * items still belong to this server. Only spelling is evened out; another scheme,
 * port or path is a different address.
 */
fun normalizedServerUrl(url: String): String {
    val trimmed = url.trim()
    val uri = runCatching { URI(trimmed) }.getOrNull()
    val scheme = uri?.scheme?.lowercase()
    val host = uri?.host?.lowercase()
    if (scheme == null || host == null) return trimmed
    val userInfo = uri.rawUserInfo?.let { "$it@" }.orEmpty()
    val port = uri.port
        .takeIf { it != -1 && it != DEFAULT_PORTS[scheme] }
        ?.let { ":$it" }
        .orEmpty()
    val query = uri.rawQuery?.let { "?$it" }.orEmpty()
    return "$scheme://$userInfo$host$port${uri.rawPath.orEmpty().trimEnd('/')}$query"
}

private val DEFAULT_PORTS = mapOf("http" to 80, "https" to 443)
