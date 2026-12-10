package com.mycorrhizal.crm.e2e

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * RFC 6238 TOTP (6 digits, HMAC-SHA1, 30-second step) for the E2E 2FA tests
 * (issue #3470). The backend stores a base32 secret minted by
 * `pquerna/otp`; this mirrors the defaults that `services.ValidateTOTPStep`
 * validates (SHA1 / six digits / ±1 step window, issue #873).
 *
 * Codes are computed on the instrumentation host's clock, which is the
 * emulator's clock and the test backend's clock on the same machine. The
 * `offsetSteps` argument lets a test walk the adjacent counters (S-1, S, S+1)
 * so a boundary tick cannot make a login flaky — the server accepts all three.
 */
internal object Totp {
    const val STEP_SECONDS = 30L
    private const val DIGITS = 1_000_000
    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    /** The time counter (Unix seconds / 30) at [epochSeconds]. */
    fun stepAt(epochSeconds: Long = nowSeconds()): Long = epochSeconds / STEP_SECONDS

    /** The code for the counter at [epochSeconds] plus [offsetSteps]. */
    fun codeAt(secret: String, epochSeconds: Long = nowSeconds(), offsetSteps: Int = 0): String {
        val counter = stepAt(epochSeconds) + offsetSteps
        require(counter >= 0) { "TOTP counter must not be negative" }
        val key = base32Decode(secret)
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key, "HmacSHA1"))
        val digest = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array())
        val offset = digest[digest.size - 1].toInt() and 0x0f
        val binary = ((digest[offset].toInt() and 0x7f) shl 24) or
            ((digest[offset + 1].toInt() and 0xff) shl 16) or
            ((digest[offset + 2].toInt() and 0xff) shl 8) or
            (digest[offset + 3].toInt() and 0xff)
        return (binary % DIGITS).toString().padStart(6, '0')
    }

    fun nowSeconds(): Long = System.currentTimeMillis() / 1_000L

    /** RFC 4648 base32 decode (uppercase, optional padding/spaces ignored). */
    fun base32Decode(secret: String): ByteArray {
        val cleaned = secret.uppercase().filterNot { it.isWhitespace() }.trimEnd('=')
        require(cleaned.isNotEmpty()) { "TOTP secret is empty" }
        val out = ByteArrayOutputStream(cleaned.length * 5 / 8)
        var buffer = 0L
        var bitsLeft = 0
        for (character in cleaned) {
            val value = BASE32_ALPHABET.indexOf(character)
            require(value >= 0) { "invalid base32 character '$character'" }
            buffer = (buffer shl 5) or value.toLong()
            bitsLeft += 5
            if (bitsLeft >= 8) {
                bitsLeft -= 8
                out.write(((buffer shr bitsLeft) and 0xff).toInt())
            }
        }
        return out.toByteArray()
    }
}
