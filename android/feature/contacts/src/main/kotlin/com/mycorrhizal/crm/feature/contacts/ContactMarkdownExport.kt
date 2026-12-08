package com.mycorrhizal.crm.feature.contacts

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.mycorrhizal.crm.model.network.ContactMarkdownDocument
import com.mycorrhizal.crm.ui.R
import java.io.File
import java.io.IOException

/** MIME type for the Share chooser and the Storage Access Framework create-document picker. */
internal const val MARKDOWN_MIME_TYPE = "text/markdown"

/**
 * Issue #3358: hand [document] to the system share sheet as `text/markdown`, through a cache file
 * exposed by FileProvider (same plumbing as the vCard export). The bytes are written untouched so
 * the shared file matches the API response. Returns false when the file could not be staged or no
 * app can handle the share, so the caller can announce the failure.
 */
internal fun shareContactMarkdown(
    context: Context,
    document: ContactMarkdownDocument,
    // Seam for unit tests: the real FileProvider is declared by :app's manifest.
    uriFor: (File) -> Uri = {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it)
    }
): Boolean {
    val uri = try {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, document.filename)
        file.writeBytes(document.bytes)
        uriFor(file)
    } catch (_: IOException) {
        return false
    } catch (_: IllegalArgumentException) {
        // FileProvider cannot map the staged file (misconfigured provider paths).
        return false
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = MARKDOWN_MIME_TYPE
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return try {
        context.startActivity(
            Intent.createChooser(intent, context.getString(R.string.contact_export_share_title))
        )
        true
    } catch (_: android.content.ActivityNotFoundException) {
        false
    }
}

/**
 * Issue #3358: write [bytes] verbatim to the document the user picked in the Storage Access
 * Framework. Truncating mode so re-saving over an existing file never leaves a stale tail.
 * Returns false when the provider refuses or the write fails.
 */
internal fun writeContactMarkdown(resolver: ContentResolver, uri: Uri, bytes: ByteArray): Boolean =
    try {
        resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } != null
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }
