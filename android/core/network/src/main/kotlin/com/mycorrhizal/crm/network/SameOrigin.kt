package com.mycorrhizal.crm.network

import okhttp3.HttpUrl

/**
 * Same scheme, host and port. [HttpUrl.port] is already the scheme's default when the URL names
 * none. Anything that only the configured server may see or signal must compare all three.
 */
internal fun HttpUrl.isSameOrigin(other: HttpUrl): Boolean =
    scheme == other.scheme && host == other.host && port == other.port
