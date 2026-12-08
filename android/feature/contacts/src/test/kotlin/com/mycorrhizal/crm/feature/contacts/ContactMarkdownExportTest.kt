package com.mycorrhizal.crm.feature.contacts

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.model.network.ContactMarkdownDocument
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ContactMarkdownExportTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val bytes = "# Dana White\n\nnon-ascii: é — ✓\n".toByteArray()

    @Test
    fun `share hands a text-markdown stream with the exact bytes to the chooser`() {
        val document = ContactMarkdownDocument("Dana White.md", bytes)

        // The screen passes an Activity context, which needs no NEW_TASK flag.
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        assertTrue(shareContactMarkdown(activity, document) { Uri.fromFile(it) })

        val chooser = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        assertNotNull(send)
        assertEquals(Intent.ACTION_SEND, send!!.action)
        assertEquals("text/markdown", send.type)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val staged = File(File(activity.cacheDir, "exports"), "Dana White.md")
        assertEquals(bytes.toList(), staged.readBytes().toList())
    }

    @Test
    fun `write stores the exact bytes and truncates an existing file`() {
        val target = File(app.cacheDir, "picked.md").apply { writeText("x".repeat(500)) }
        val uri = Uri.fromFile(target)

        assertTrue(writeContactMarkdown(app.contentResolver, uri, bytes))

        assertEquals(bytes.toList(), target.readBytes().toList())
    }

    @Test
    fun `write reports failure when the provider has no stream`() {
        val uri = Uri.parse("content://no.such.provider/doc")

        assertFalse(writeContactMarkdown(app.contentResolver, uri, bytes))
    }

    @Test
    fun `share reports failure when the staging directory is unusable`() {
        // A regular file where the exports directory must be makes staging fail with IOException.
        val exports = File(app.cacheDir, "exports")
        exports.deleteRecursively()
        exports.writeText("not a directory")
        try {
            val document = ContactMarkdownDocument("a.md", bytes)
            assertFalse(shareContactMarkdown(app, document) { Uri.fromFile(it) })
        } finally {
            exports.delete()
        }
    }

    @Test
    fun `mime type constant is text markdown`() {
        assertEquals("text/markdown", MARKDOWN_MIME_TYPE)
    }
}
