package com.mycorrhizal.crm.model.network

/**
 * Issue #3358: one contact rendered as Markdown by `GET /api/v1/contacts/:id/export.md`.
 *
 * [bytes] is the response body verbatim (never re-encoded) so Share and Save produce the same
 * document the web download and the API return. [filename] is the server's sanitized
 * `Content-Disposition` name, already reduced to a bare `.md` file name by the client.
 */
data class ContactMarkdownDocument(val filename: String, val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean = other is ContactMarkdownDocument &&
        filename == other.filename && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = 31 * filename.hashCode() + bytes.contentHashCode()

    companion object {
        /** Used when the server sends no usable `Content-Disposition` filename. */
        const val FALLBACK_FILENAME = "contact.md"
    }
}
