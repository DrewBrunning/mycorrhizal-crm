package com.mycorrhizal.crm.ui.avatar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import com.mycorrhizal.crm.ui.theme.LocalAvatarColors

private const val INITIALS_SCALE = 0.4f

/**
 * A photo-less avatar (#3183): [initials] in the theme's `contrastText` on the palette fill that
 * [avatarPaletteIndex] picks for [seed]. The initials are decorative; TalkBack reads
 * [contentDescription] (the contact's name), or nothing when it is null.
 */
@Composable
fun InitialsAvatar(initials: String, seed: String, size: Dp, contentDescription: String? = null) {
    val fills = LocalAvatarColors.current
    val fill = fills[avatarPaletteIndex(seed) % fills.size]
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(fill.main)
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else {
                    Modifier.clearAndSetSemantics { }
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = initials,
            color = fill.contrastText,
            // Scales with the avatar, not the user's font size, so it stays inside the circle.
            fontSize = with(LocalDensity.current) { (size * INITIALS_SCALE).toSp() },
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.clearAndSetSemantics { }
        )
    }
}
