package com.mycorrhizal.crm.ui.components

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BiometricIconsTest {

    @Test
    fun `fingerprint and face both draw when both are reported`() {
        assertEquals(
            listOf(BiometricGlyph.FINGERPRINT, BiometricGlyph.FACE),
            biometricGlyphs(fingerprint = true, face = true)
        )
    }

    @Test
    fun `face-only devices use the face-recognition glyph`() {
        assertEquals(
            listOf(BiometricGlyph.FACE),
            biometricGlyphs(fingerprint = false, face = true)
        )
    }

    @Test
    fun `fingerprint-only and unknown devices use the fingerprint glyph`() {
        assertEquals(
            listOf(BiometricGlyph.FINGERPRINT),
            biometricGlyphs(fingerprint = true, face = false)
        )
        assertEquals(
            listOf(BiometricGlyph.FINGERPRINT),
            biometricGlyphs(fingerprint = false, face = false)
        )
    }

    @Test
    fun `modalities come from the package feature flags`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadow = shadowOf(context.packageManager)

        shadow.setSystemFeature(PackageManager.FEATURE_FINGERPRINT, true)
        shadow.setSystemFeature("android.hardware.biometrics.face", false)
        assertEquals(true to false, biometricModalities(context))

        shadow.setSystemFeature(PackageManager.FEATURE_FINGERPRINT, false)
        shadow.setSystemFeature("android.hardware.biometrics.face", true)
        assertEquals(false to true, biometricModalities(context))

        shadow.setSystemFeature(PackageManager.FEATURE_FINGERPRINT, true)
        shadow.setSystemFeature("android.hardware.biometrics.face", true)
        assertEquals(true to true, biometricModalities(context))
    }
}
