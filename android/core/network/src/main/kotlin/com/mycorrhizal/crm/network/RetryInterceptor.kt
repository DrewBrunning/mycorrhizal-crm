package com.mycorrhizal.crm.network

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.Response

/** Marks a request OkHttp must never replay automatically, even though its method is idempotent. */
internal object AccountDeletionRequestTag

/**
 * Retries idempotent requests (GET/HEAD/PUT/DELETE) on network errors and
 * 5xx responses with exponential backoff. Non-idempotent requests (POST) are
 * never retried to avoid duplicating server side effects. Interceptors are
 * synchronous, so backoff uses a blocking sleep.
 *
 * A request carrying `If-Match` is never retried: a write that committed and then
 * lost its response would be replayed with a stale precondition and surface as a
 * 412 conflict on the user's own write. The account deletion (issue #3898) is
 * tagged [AccountDeletionRequestTag] and never retried either: a replay after a
 * committed delete would answer 401, and with 2FA the first code is already used
 * up. A request whose body is one-shot carries a single-use code or proof and is never retried
 * (issue #4182). A cancelled call and an interrupted thread stop immediately, and 429 is
 * never retried (it is not a 5xx; the caller decides how to back off).
 */
class RetryInterceptor(private val maxRetries: Int = 3, private val baseDelayMs: Long = 500) :
    Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        var attempt = 0
        while (true) {
            val request = chain.request()
            val idempotent = request.method in IDEMPOTENT_METHODS &&
                request.header("If-Match") == null &&
                request.body?.isOneShot() != true &&
                request.tag(AccountDeletionRequestTag::class.java) == null

            try {
                val response = chain.proceed(request)
                val retryable = idempotent &&
                    attempt < maxRetries &&
                    response.code in 500..599 &&
                    !chain.call().isCanceled()
                if (retryable) {
                    response.close()
                    attempt++
                    sleep(backoffMillis(attempt))
                    continue
                }
                return response
            } catch (e: IOException) {
                if (attempt >= maxRetries || !idempotent || chain.call().isCanceled()) throw e
                attempt++
                sleep(backoffMillis(attempt))
            }
        }
    }

    private fun backoffMillis(attempt: Int): Long = baseDelayMs * (1L shl (attempt - 1))

    private fun sleep(millis: Long) {
        try {
            TimeUnit.MILLISECONDS.sleep(millis)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Retry backoff interrupted").apply { initCause(e) }
        }
    }

    companion object {
        private val IDEMPOTENT_METHODS = setOf("GET", "HEAD", "PUT", "DELETE", "OPTIONS", "TRACE")
    }
}
