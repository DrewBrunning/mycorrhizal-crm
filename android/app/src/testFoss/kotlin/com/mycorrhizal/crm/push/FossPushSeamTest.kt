package com.mycorrhizal.crm.push

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Issue #3472: the FOSS distribution (the one F-Droid builds) must never enroll
 * a device or try to fetch a token. The instrumented nightly leg exercises the
 * same seam through the real Hilt graph; this JVM twin runs in the existing
 * `:app:testFossDebugUnitTest` PR leg, so a regression fails on the PR that
 * causes it and the first proof that the test can fail does not need an
 * emulator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FossPushSeamTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `foss reports push permanently unavailable`() {
        assertFalse(FossPushModule.provideFcmAvailability().isAvailable(context))
    }

    @Test
    fun `foss token source fails loudly if the availability guard is bypassed`() {
        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking { FossPushModule.provideFcmTokenSource().token() }
        }
        assertTrue(
            "the token source must name the FOSS posture, got: ${error.message}",
            error.message.orEmpty().contains("FCM is not available in the FOSS build")
        )
    }
}
