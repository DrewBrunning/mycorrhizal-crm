package com.mycorrhizal.crm.data.session

import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.model.LeftBehind
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Serializes [ProfilesSnapshot] to/from the single DataStore string slot ADR
 * 0028 Decision 1 calls for. Deliberately a tiny hand-rolled tab/newline codec
 * (with URL-encoded URL/label fields) rather than a general JSON binding: the
 * shape is fixed and the parser must be trivially unit-testable on the JVM.
 *
 * A row is `id \t kind \t encodedUrl \t encodedLabel [\t archived [\t lastUserId [\t leftBehind [\t retentionHours [\t awaitingUser [\t heldAnswered]]]]]]`.
 * Trailing unset columns are omitted and unset ones before a set one are empty. The fifth
 * column (`1` = read-only archive, issue #1265), the sixth (issue #3453) and the seventh
 * (issue #4339, `attachments,photos,images` with an empty count for unknown) and the eighth
 * (ADR 0052, the server's idempotency key retention in hours) and the ninth (issue #4321,
 * `1` = the sign-in has not said who it is) and the tenth (issue #4327, `1` = held items were
 * answered "Not the same" since signing in) are absent on rows written before they existed. A damaged seventh or eighth drops only that value. Malformed rows are
 * dropped rather than throwing — a corrupt prefs entry must not brick startup
 * (ADR-0002: degrade, don't crash); at worst the user re-adds a profile.
 */
internal object ServerProfileCodec {

    private const val KIND_REMOTE = "remote"
    private const val KIND_LOCAL = "local"
    private const val SET_FLAG = "1"

    fun encode(snapshot: ProfilesSnapshot): String =
        snapshot.profiles.joinToString("\n") { profile ->
            val kind = when (profile.kind) {
                is ServerProfileKind.Remote -> KIND_REMOTE
                ServerProfileKind.Local -> KIND_LOCAL
            }
            val url = profile.remoteUrl.orEmpty()
            val columns = listOf(profile.id, kind, enc(url), enc(profile.label))
            val optional = listOf(
                if (profile.archived) SET_FLAG else "",
                profile.lastUserId?.toString().orEmpty(),
                profile.leftBehind?.let { encodeCounts(it) }.orEmpty(),
                profile.idempotencyRetentionHours?.toString().orEmpty(),
                if (profile.awaitingUser) SET_FLAG else "",
                if (profile.heldQuestionDismissed) SET_FLAG else ""
            ).dropLastWhile { it.isEmpty() }
            (columns + optional).joinToString("\t")
        }

    fun decode(raw: String?, activeId: String?): ProfilesSnapshot {
        val profiles = raw
            ?.lineSequence()
            ?.mapNotNull { decodeRow(it) }
            ?.toList()
            .orEmpty()
        val resolvedActive = activeId?.takeIf { id -> profiles.any { it.id == id } }
            ?: profiles.firstOrNull()?.id
        return ProfilesSnapshot(profiles = profiles, activeProfileId = resolvedActive)
    }

    private fun decodeRow(row: String): ServerProfile? {
        if (row.isBlank()) return null
        val parts = row.split('\t')
        if (parts.size !in 4..10) return null
        val id = parts[0].takeIf { it.isNotBlank() } ?: return null
        val label = dec(parts[3])
        val kind = when (parts[1]) {
            KIND_REMOTE -> ServerProfileKind.Remote(dec(parts[2]))
            KIND_LOCAL -> ServerProfileKind.Local
            else -> return null
        }
        return ServerProfile(
            id = id,
            kind = kind,
            label = label,
            archived = parts.getOrNull(4) == SET_FLAG,
            lastUserId = parts.getOrNull(5)?.toIntOrNull(),
            leftBehind = parts.getOrNull(6)?.let { decodeCounts(it) },
            idempotencyRetentionHours = parts.getOrNull(7)?.toIntOrNull()?.takeIf { it >= 0 },
            awaitingUser = parts.getOrNull(8) == SET_FLAG,
            heldQuestionDismissed = parts.getOrNull(9) == SET_FLAG
        )
    }

    private fun encodeCounts(counts: LeftBehind): String =
        listOf(counts.attachments, counts.photos, counts.images)
            .joinToString(",") { it?.toString().orEmpty() }

    private fun decodeCounts(column: String): LeftBehind? {
        val parts = column.split(',')
        val valid = parts.size == 3 &&
            parts.all { it.isEmpty() || (it.toIntOrNull() ?: -1) >= 0 }
        if (!valid) return null
        val (attachments, photos, images) = parts.map { it.toIntOrNull() }
        return LeftBehind(attachments, photos, images)
    }

    private fun enc(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun dec(value: String): String = runCatching {
        URLDecoder.decode(value, Charsets.UTF_8.name())
    }.getOrDefault(value)
}
