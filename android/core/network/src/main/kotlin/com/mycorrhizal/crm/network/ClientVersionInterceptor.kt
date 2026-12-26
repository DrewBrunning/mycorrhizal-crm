package com.mycorrhizal.crm.network

import android.os.Build
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/** Supplies the app's own versionName synchronously (issue #692). */
fun interface ClientVersionProvider {
    fun versionName(): String?
}

/**
 * Identifies the app on every request to the configured API server: its
 * versionName as `X-Client-Version` (issue #692) and, as `User-Agent`, the app
 * name, app version and Android version (issue #4025). The device model is
 * deliberately not sent.
 *
 * The version header is the one-direction auth exchange the compatibility
 * policy calls for: the client tells the server its version, and the server
 * logs it and refuses authentication when the version is below its configured
 * MIN_CLIENT_VERSION floor — the authoritative backstop for a client that
 * skips its own client-side gate. The User-Agent is what the server stores on a
 * session, so the Active sessions list can name the device instead of showing
 * OkHttp's `okhttp/x`.
 *
 * The headers are only attached when the request targets the configured server
 * origin (the same host check [AuthInterceptor] uses): this OkHttpClient is
 * shared with Coil for image loading, and the app's version must not leak to
 * arbitrary external image hosts. A header the caller already set is kept.
 *
 * A blank version is omitted entirely rather than sent as an empty string — the
 * server treats a present-but-invalid value as a rejected client once a floor
 * is declared, so an unstamped build must not advertise a value it cannot back.
 */
class ClientVersionInterceptor(
    private val versionProvider: ClientVersionProvider,
    private val baseUrlProvider: BaseUrlProvider,
    // Build.VERSION.RELEASE is null under plain JVM unit tests.
    private val androidRelease: () -> String? = { Build.VERSION.RELEASE }
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val version = versionProvider.versionName()
        if (version.isNullOrBlank()) {
            return chain.proceed(request)
        }
        val base = baseUrlProvider.baseUrl().toHttpUrlOrNull()
        if (base == null || request.url.host != base.host) {
            return chain.proceed(request)
        }
        val identified = request.newBuilder()
        if (request.header(CLIENT_VERSION_HEADER) == null) {
            identified.header(CLIENT_VERSION_HEADER, version)
        }
        if (request.header(USER_AGENT_HEADER) == null) {
            identified.header(USER_AGENT_HEADER, userAgent(version))
        }
        return chain.proceed(identified.build())
    }

    /** `Mycorrhizal/<version> (Android <release>)`; both clients' describeUserAgent parse it. */
    private fun userAgent(version: String): String {
        // OkHttp throws on non-ASCII header values, and the release string is the ROM's.
        val release = androidRelease().orEmpty().headerSafe()
        val platform = if (release.isEmpty()) "Android" else "Android $release"
        return "Mycorrhizal/${version.headerSafe()} ($platform)"
    }

    private fun String.headerSafe(): String = filter { it in ' '..'~' }.trim()

    companion object {
        /** Mirrors backend/middleware/client_version.go's ClientVersionHeader. */
        const val CLIENT_VERSION_HEADER = "X-Client-Version"
        private const val USER_AGENT_HEADER = "User-Agent"
    }
}
