package com.mycorrhizal.crm.feature.contacts

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import coil3.compose.AsyncImage
import com.mycorrhizal.crm.ui.LocalServerUrl
import com.mycorrhizal.crm.ui.avatar.InitialsAvatar
import com.mycorrhizal.crm.ui.avatar.contactInitials
import com.mycorrhizal.crm.ui.avatar.contactInitialsFromName
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.resolveServerUri

/**
 * A contact's circular avatar. Renders a photo from:
 *  - a `data:` URI (the server's current wire format for thumbnails), decoded
 *    directly to a Bitmap — the reliable path on every device/Coil version;
 *  - a relative path (the M6 profile-picture URL, e.g.
 *    `/api/v1/contacts/{id}/profile_picture?thumbnail=true`), resolved against
 *    the placeholder origin so the shared OkHttp stack's BaseUrlInterceptor
 *    rewrites it onto the configured server and AuthInterceptor attaches the
 *    JWT — the ImageLoader is wired to that same client (M5 §3.1);
 *  - an absolute http(s) URL via Coil;
 *  - with no photo, two initials on the active theme's avatar palette (web #3092 parity, #3183):
 *    the fill is picked by [seed] (the contact id; falls back to the name), the initials come from
 *    [givenName]/[familyName] or, for single-string records, [name]. The person icon remains only
 *    when there are no initials.
 *
 * Handles both the list's flat `photoThumbnail` and the detail's
 * `card.media[].uri` (kind=photo), which the detail endpoint guarantees via
 * buildMedia.
 *
 * [onClick] makes the avatar a button — the profile-photo upload entry point
 * on the detail screen (web's `ContactHeader` avatar), mirroring that
 * placement. [onClickLabel] is the TalkBack action label for the click (read
 * as "double tap to <label>"); use a lowercase verb phrase. When [onClick] is
 * null the avatar is plain (the list rows).
 */
@Composable
fun ContactAvatar(
    photoUri: String?,
    contentDescription: String?,
    size: Dp,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    seed: String? = null,
    givenName: String? = null,
    familyName: String? = null,
    name: String? = null
) {
    val serverOrigin = LocalServerUrl.current
    val uri = photoUri?.trim()?.takeIf { it.isNotEmpty() }
    val resolvedUri = resolvePhotoUri(uri, serverOrigin)
    val isHttp = resolvedUri != null && resolvedUri.startsWith("http")
    val dataBitmap = remember(uri) {
        if (uri != null && uri.startsWith("data:")) decodeDataUri(uri) else null
    }
    val sized = modifier.size(size)
    Box(
        modifier = if (onClick != null) {
            sized.focusRing(CircleShape)
                .clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
        } else {
            sized
        },
        contentAlignment = Alignment.Center
    ) {
        val imageBitmap = dataBitmap
        when {
            imageBitmap != null -> {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(size).clip(CircleShape)
                )
            }

            isHttp -> {
                AsyncImage(
                    model = resolvedUri,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(size).clip(CircleShape)
                )
            }

            else -> {
                val fullName = listOfNotNull(
                    givenName,
                    familyName
                ).joinToString(" ").ifBlank { name.orEmpty() }
                val initials = if (!givenName.isNullOrBlank() || !familyName.isNullOrBlank()) {
                    contactInitials(givenName.orEmpty(), familyName.orEmpty())
                } else {
                    contactInitialsFromName(name.orEmpty())
                }
                if (initials.isEmpty()) {
                    PersonFallback(size, contentDescription)
                } else {
                    InitialsAvatar(
                        initials = initials,
                        seed = seed?.takeIf { it.isNotBlank() } ?: fullName,
                        size = size,
                        contentDescription = contentDescription
                    )
                }
            }
        }
    }
}

/** The M5 §3.1 profile-photo resolution; see [resolveServerUri]. */
internal fun resolvePhotoUri(uri: String?, serverOrigin: String): String? =
    resolveServerUri(uri, serverOrigin)

/** Decodes a `data:image/...;base64,<data>` URI into an [ImageBitmap], or null. */
private fun decodeDataUri(uri: String): ImageBitmap? {
    val comma = uri.indexOf(',')
    if (comma < 0) return null
    val base64 = uri.substring(comma + 1)
    return try {
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    } catch (_: Exception) {
        null
    }
}

@Composable
private fun PersonFallback(size: Dp, contentDescription: String?) {
    Box(
        modifier = Modifier.size(size).clip(CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = ColorPainter(MaterialTheme.colorScheme.surfaceVariant),
            contentDescription = contentDescription,
            modifier = Modifier.matchParentSize()
        )
        Icon(
            imageVector = Icons.Outlined.Person,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(size * 0.6f)
        )
    }
}
