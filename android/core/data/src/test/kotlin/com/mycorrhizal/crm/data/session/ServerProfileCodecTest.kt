package com.mycorrhizal.crm.data.session

import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.model.LeftBehind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR 0028 Decision 1: the profile list is persisted in one DataStore string
 * slot. The codec must round-trip labels/URLs with awkward characters (tabs,
 * newlines, `&`, `=`) and must degrade on a corrupt row rather than throw.
 */
class ServerProfileCodecTest {

    @Test
    fun `an answered held question is remembered, and absent from older rows`() {
        val profile = ServerProfile(
            id = "p1",
            kind = ServerProfileKind.Remote("https://a.example"),
            label = "a",
            heldQuestionDismissed = true
        )

        val decoded = ServerProfileCodec.decode(
            ServerProfileCodec.encode(ProfilesSnapshot(listOf(profile), "p1")),
            "p1"
        )

        assertEquals(true, decoded.profiles.single().heldQuestionDismissed)
        val old = ServerProfileCodec.decode("p1\tremote\thttps%3A%2F%2Fa.example\ta", "p1")
        assertEquals(false, old.profiles.single().heldQuestionDismissed)
    }

    private fun remote(id: String, url: String, label: String) =
        ServerProfile(id, ServerProfileKind.Remote(url), label)

    @Test
    fun `round-trips remote and local profiles with their active id`() {
        val snapshot = ProfilesSnapshot(
            profiles = listOf(
                remote("p1", "https://one.example.com", "One"),
                ServerProfile("p2", ServerProfileKind.Local, "On this device")
            ),
            activeProfileId = "p2"
        )

        val decoded = ServerProfileCodec.decode(ServerProfileCodec.encode(snapshot), "p2")

        assertEquals(snapshot, decoded)
    }

    @Test
    fun `round-trips labels and urls containing separators and unicode`() {
        val snapshot = ProfilesSnapshot(
            profiles = listOf(
                remote("p1", "https://one.example.com/path?a=1&b=2", "Wörk\tand\nnewline")
            ),
            activeProfileId = "p1"
        )

        val decoded = ServerProfileCodec.decode(ServerProfileCodec.encode(snapshot), "p1")

        assertEquals(snapshot, decoded)
    }

    @Test
    fun `null raw decodes to an empty snapshot`() {
        assertEquals(ProfilesSnapshot(), ServerProfileCodec.decode(null, "p1"))
    }

    @Test
    fun `malformed rows are dropped rather than throwing`() {
        val raw = "not-enough-columns\tremote\tx\n" +
            "p2\tunknownkind\thttps%3A%2F%2Ftwo.example\tTwo\n" +
            "\tremote\thttps%3A%2F%2Fthree.example\tThree\n" +
            "p4\tremote\thttps%3A%2F%2Ffour.example\tFour"

        val decoded = ServerProfileCodec.decode(raw, "p2")

        // Only the one well-formed row survives; the malformed ones are dropped.
        assertEquals(1, decoded.profiles.size)
        assertEquals("p4", decoded.profiles.single().id)
    }

    @Test
    fun `active id falls back to the first profile when the stored one is unknown`() {
        val snapshot = ProfilesSnapshot(
            profiles = listOf(remote("p1", "https://one.example.com", "One")),
            activeProfileId = "p1"
        )

        val decoded = ServerProfileCodec.decode(ServerProfileCodec.encode(snapshot), "missing")

        assertEquals("p1", decoded.activeProfileId)
    }

    @Test
    fun `active id is null when there are no profiles`() {
        assertNull(ServerProfileCodec.decode("", "p1").activeProfileId)
        assertTrue(ServerProfileCodec.decode("", "p1").profiles.isEmpty())
    }

    @Test
    fun `round-trips the archived flag on a local profile`() {
        val snapshot = ProfilesSnapshot(
            profiles = listOf(
                remote("p1", "https://one.example.com", "One"),
                ServerProfile("p2", ServerProfileKind.Local, "On this device", archived = true)
            ),
            activeProfileId = "p1"
        )

        val decoded = ServerProfileCodec.decode(ServerProfileCodec.encode(snapshot), "p1")

        assertEquals(snapshot, decoded)
        assertTrue(decoded.profiles[1].archived)
        assertEquals(false, decoded.profiles[0].archived)
    }

    @Test
    fun `a row written before the archived column existed decodes as not archived`() {
        val legacyRow = "p1\tlocal\t\tOn+this+device"

        val decoded = ServerProfileCodec.decode(legacyRow, "p1")

        assertEquals(1, decoded.profiles.size)
        assertEquals(false, decoded.profiles.single().archived)
    }

    @Test
    fun `an unarchived profile is still written as the four-column row`() {
        val encoded = ServerProfileCodec.encode(
            ProfilesSnapshot(
                profiles = listOf(remote("p1", "https://one.example.com", "One")),
                activeProfileId = "p1"
            )
        )

        assertEquals(3, encoded.count { it == '\t' })
    }

    @Test
    fun `lastUserId round-trips for archived and unarchived profiles`() {
        val snapshot = ProfilesSnapshot(
            profiles = listOf(
                remote("p1", "https://one.example.com", "One").copy(lastUserId = 7),
                ServerProfile(
                    "p2",
                    ServerProfileKind.Local,
                    "Local",
                    archived = true,
                    lastUserId = 9
                ),
                remote("p3", "https://three.example.com", "Three")
            ),
            activeProfileId = "p1"
        )

        val decoded = ServerProfileCodec.decode(ServerProfileCodec.encode(snapshot), "p1")

        assertEquals(snapshot, decoded)
        assertEquals(listOf<Int?>(7, 9, null), decoded.profiles.map { it.lastUserId })
        assertEquals(false, decoded.profiles[0].archived)
    }

    // --- Issue #4339: what a move left behind (seventh column) ---

    private fun moved(leftBehind: LeftBehind?, lastUserId: Int? = null) = ServerProfile(
        "p2",
        ServerProfileKind.Local,
        "Local",
        archived = true,
        lastUserId = lastUserId,
        leftBehind = leftBehind
    )

    @Test
    fun `leftBehind round-trips, keeping unknown apart from zero`() {
        listOf(
            moved(LeftBehind(12, 0, 3)),
            moved(LeftBehind(0, 0, 0)),
            moved(LeftBehind(null, 1, null), lastUserId = 9),
            moved(LeftBehind(null, null, null)),
            moved(null, lastUserId = 9)
        ).forEach { profile ->
            val snapshot = ProfilesSnapshot(listOf(profile), activeProfileId = "p2")
            assertEquals(
                snapshot,
                ServerProfileCodec.decode(ServerProfileCodec.encode(snapshot), "p2")
            )
        }
    }

    @Test
    fun `rows without the leftBehind column still decode`() {
        listOf(
            "p2\tlocal\t\tLocal",
            "p2\tlocal\t\tLocal\t1",
            "p2\tlocal\t\tLocal\t1\t9"
        ).forEach { row ->
            val profile = ServerProfileCodec.decode(row, "p2").profiles.single()
            assertNull(row, profile.leftBehind)
        }
    }

    @Test
    fun `a damaged leftBehind column loses only the counts, never the profile`() {
        listOf("x", "1,2", "1,2,3,4", "a,b,c", "-1,0,0", "").forEach { column ->
            val profile = ServerProfileCodec
                .decode("p2\tlocal\t\tLocal\t1\t9\t$column", "p2").profiles.single()
            assertTrue(column, profile.archived)
            assertEquals(column, 9, profile.lastUserId)
            assertNull(column, profile.leftBehind)
        }
    }

    // --- ADR 0052 / issue #4318: idempotency key retention (eighth column) ---

    @Test
    fun `retention round-trips with and without the earlier optional columns`() {
        listOf<Int?>(null, 0, 24).forEach { hours ->
            listOf(
                remote("p2", "https://one.example.com", "One"),
                remote("p2", "https://one.example.com", "One").copy(lastUserId = 7),
                moved(null),
                moved(null, lastUserId = 9)
            ).forEach { base ->
                val profile = base.copy(idempotencyRetentionHours = hours)
                val snapshot = ProfilesSnapshot(listOf(profile), activeProfileId = "p2")
                assertEquals(
                    snapshot,
                    ServerProfileCodec.decode(ServerProfileCodec.encode(snapshot), "p2")
                )
            }
        }
    }

    @Test
    fun `leftBehind survives next to the retention`() {
        val profile = moved(LeftBehind(12, null, 3), lastUserId = 9)
            .copy(idempotencyRetentionHours = 24)
        val snapshot = ProfilesSnapshot(listOf(profile), activeProfileId = "p2")

        assertEquals(snapshot, ServerProfileCodec.decode(ServerProfileCodec.encode(snapshot), "p2"))
    }

    @Test
    fun `a set retention writes the earlier unset columns empty`() {
        val profile = remote("p1", "https://one.example.com", "One")
            .copy(idempotencyRetentionHours = 24)

        val encoded = ServerProfileCodec.encode(ProfilesSnapshot(listOf(profile), "p1"))

        assertTrue(encoded, encoded.endsWith("\tOne\t\t\t\t24"))
    }

    @Test
    fun `rows of four to seven columns decode with no retention`() {
        listOf(
            "p2\tlocal\t\tLocal",
            "p2\tlocal\t\tLocal\t1",
            "p2\tlocal\t\tLocal\t1\t9",
            "p2\tlocal\t\tLocal\t1\t9\t1,2,3"
        ).forEach { row ->
            val profile = ServerProfileCodec.decode(row, "p2").profiles.single()
            assertNull(row, profile.idempotencyRetentionHours)
        }
    }

    @Test
    fun `a damaged retention column loses only the value, never the profile`() {
        listOf("x", "-1", "").forEach { column ->
            val profile = ServerProfileCodec
                .decode("p2\tlocal\t\tLocal\t1\t9\t1,2,3\t$column", "p2").profiles.single()
            assertEquals(column, LeftBehind(1, 2, 3), profile.leftBehind)
            assertNull(column, profile.idempotencyRetentionHours)
        }
    }

    @Test
    fun `a row with more columns than are known is dropped`() {
        val raw = "p2\tlocal\t\tLocal\t1\t9\t1,2,3\t24\t1\t1\textra"

        assertTrue(ServerProfileCodec.decode(raw, "p2").profiles.isEmpty())
    }

    @Test
    fun `a sign-in still waiting for its user round-trips`() {
        val profile = ServerProfile(
            id = "p1",
            kind = ServerProfileKind.Remote("https://a.example"),
            label = "a",
            lastUserId = 7,
            awaitingUser = true
        )

        val decoded = ServerProfileCodec.decode(
            ServerProfileCodec.encode(ProfilesSnapshot(listOf(profile), "p1")),
            "p1"
        )

        assertEquals(listOf(profile), decoded.profiles)
    }
}
