package com.mycorrhizal.crm.ui.components

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.R

/** A biometric modality the device reports it can present to the OS prompt. */
enum class BiometricGlyph { FINGERPRINT, FACE }

/** Face is a non-public constant on every API level we ship, so name the feature explicitly. */
private const val FEATURE_FACE = "android.hardware.biometrics.face"

/**
 * What to draw on a biometric action. Fingerprint is the default when neither
 * feature flag is reported: it is still the common case, and the text label is
 * the accessible name, so the glyph is decorative either way. Both are drawn
 * when the device has both (Pixel 8a and most modern flagships).
 */
fun biometricGlyphs(fingerprint: Boolean, face: Boolean): List<BiometricGlyph> = when {
    fingerprint && face -> listOf(BiometricGlyph.FINGERPRINT, BiometricGlyph.FACE)
    face -> listOf(BiometricGlyph.FACE)
    else -> listOf(BiometricGlyph.FINGERPRINT)
}

fun biometricModalities(context: Context): Pair<Boolean, Boolean> {
    val manager = context.packageManager
    return manager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT) to
        manager.hasSystemFeature(FEATURE_FACE)
}

/**
 * The decorative glyph(s) for a biometric action: MDI's fingerprint, face
 * recognition, or both. The caller's text stays the accessible name.
 */
@Composable
fun biometricActionIcons(): List<ImageVector> {
    val (fingerprint, face) = biometricModalities(LocalContext.current)
    return biometricGlyphs(fingerprint, face).map { glyph ->
        when (glyph) {
            BiometricGlyph.FINGERPRINT -> ImageVector.vectorResource(R.drawable.ic_fingerprint)
            BiometricGlyph.FACE -> ImageVector.vectorResource(R.drawable.ic_face_recognition)
        }
    }
}

/** Row of the available biometric glyphs, for use as a button's leading icon. */
@Composable
fun BiometricActionIcons(modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        biometricActionIcons().forEach { icon ->
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/** MDI's fingerprint-off glyph, for the control that disables biometric sign-in. */
@Composable
fun fingerprintOffIcon(): ImageVector = ImageVector.vectorResource(R.drawable.ic_fingerprint_off)
