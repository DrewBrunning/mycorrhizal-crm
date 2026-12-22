package com.mycorrhizal.crm.feature.contacts

import com.mycorrhizal.crm.model.network.Email
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.OnlineService
import com.mycorrhizal.crm.model.network.Phone
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.EmailSpec
import com.mycorrhizal.crm.ui.components.LinkAwareOnlineServiceSpec
import com.mycorrhizal.crm.ui.components.LinkSpec
import com.mycorrhizal.crm.ui.components.MultiValueSpec
import com.mycorrhizal.crm.ui.components.OnlineServiceSpec
import com.mycorrhizal.crm.ui.components.PhoneSpec
import com.mycorrhizal.crm.ui.components.applyPrefToggle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * M7 test cases 1–4 at the spec level: one editor serves Email/Phone/
 * OnlineService, and the guarantee the whole `withValue → copy()` interface
 * exists to provide — `id` and every unshown field survive a load → edit →
 * save round-trip, new rows get their default type, and loaded rows keep
 * theirs — is asserted for each spec rather than for one editor in the
 * abstract (the ticket explicitly demands the tests be parameterized).
 */
class MultiValueSpecTest {

    /** test case 2: pref exclusivity is list-level editor logic, not per-spec. */
    private fun <T> assertPrefExclusive(spec: MultiValueSpec<T>, first: T, second: T, third: T) {
        val toggled = applyPrefToggle(listOf(first, second, third), 1, spec)
        assertNull("the previously-preferred row must be cleared", spec.pref(toggled[0]))
        assertEquals(1, spec.pref(toggled[1]))
        assertNull("unrelated rows must stay un-preferred", spec.pref(toggled[2]))

        // Toggling the already-preferred row back off clears it.
        val toggledOff = applyPrefToggle(toggled, 1, spec)
        assertNull(spec.pref(toggledOff[1]))
    }

    @Test
    fun `email edits preserve id pref and label, write type to contexts, new rows have no default`() {
        val loaded = Email(
            id = "e1",
            address = "a@b.c",
            contexts = listOf("work"),
            pref = 1,
            label = "custom"
        )
        val edited = EmailSpec.withType(EmailSpec.withValue(loaded, "x@y.z"), "home")
        // The type writes to contexts[0] (web parity); label is X-ABLabel, preserve-only.
        assertEquals(
            Email(
                id = "e1",
                address = "x@y.z",
                contexts = listOf("home"),
                pref = 1,
                label = "custom"
            ),
            edited
        )
        // A loaded row's type is never overwritten by a default (test case 3).
        assertEquals("work", EmailSpec.type(loaded))
        // New emails carry no default type (test case 3).
        assertNull(EmailSpec.blank().contexts)

        assertPrefExclusive(
            EmailSpec,
            Email(id = "e1", address = "a@b.c", pref = 1),
            Email(address = "b@b.b"),
            Email(address = "c@c.c")
        )
    }

    @Test
    fun `label-only legacy types pre-select a known dropdown option but custom labels do not`() {
        // Issue #1724: Nadia's email has type "home" only in `label` (legacy
        // flat-Type data). The form used to show a blank dropdown while the
        // detail screen showed "home"; both now agree.
        assertEquals("home", EmailSpec.type(Email(address = "a@b.c", label = "home")))
        // Case-insensitive, like the backend's token handling.
        assertEquals("work", EmailSpec.type(Email(address = "a@b.c", label = "WORK")))
        // contexts[0] still wins when both are present.
        assertEquals(
            "work",
            EmailSpec.type(Email(address = "a@b.c", contexts = listOf("work"), label = "home"))
        )
        // A free-text X-ABLabel is not a selectable type: leave the dropdown blank.
        assertNull(EmailSpec.type(Email(address = "a@b.c", label = "custom", contexts = null)))
        // Phones use the same fallback after features/contexts; an imported
        // feature still wins over a legacy label.
        assertEquals("cell", PhoneSpec.type(Phone(number = "+1", label = "cell")))
        assertEquals(
            "voice",
            PhoneSpec.type(Phone(number = "+1", features = listOf("voice"), label = "home"))
        )
        assertEquals(
            "home",
            PhoneSpec.type(Phone(number = "+1", features = null, contexts = null, label = "home"))
        )
        assertEquals("work", OnlineServiceSpec.type(OnlineService(uri = "x", label = "work")))
        assertEquals(
            "home",
            LinkSpec.type(com.mycorrhizal.crm.model.network.Resource(uri = "x", label = "home"))
        )
    }

    @Test
    fun `phone edits preserve id pref features and label, write type to contexts, new rows default to cell`() {
        val loaded = Phone(
            id = "p1",
            number = "+1",
            contexts = listOf("work"),
            pref = 1,
            features = listOf("voice"),
            label = "custom"
        )
        val edited = PhoneSpec.withType(PhoneSpec.withValue(loaded, "+2"), "home")
        assertEquals(
            Phone(
                id = "p1",
                number = "+2",
                contexts = listOf("home"),
                pref = 1,
                features = listOf("voice"),
                label = "custom"
            ),
            edited
        )
        // A phone's type prefers features[0] (web parity), for a vCard-imported row.
        assertEquals("voice", PhoneSpec.type(loaded))
        // Without features, the type falls back to contexts[0].
        assertEquals("work", PhoneSpec.type(Phone(number = "+1", contexts = listOf("work"))))
        // T81/M7: `cell` lives in blank() — the single place a phone is genuinely new —
        // and now lands in `contexts` so the web's phoneHasToken sees it too.
        assertEquals(listOf("cell"), PhoneSpec.blank().contexts)
        assertNull(PhoneSpec.blank().id)

        assertPrefExclusive(
            PhoneSpec,
            Phone(id = "p1", number = "+1", pref = 1),
            Phone(number = "+2"),
            Phone(number = "+3")
        )
    }

    @Test
    fun `online service edits preserve service id pref and label, user moves to uri, service name editable`() {
        val loaded = OnlineService(
            id = "s1",
            service = "Signal",
            user = "@dana",
            contexts = listOf("work"),
            pref = 1,
            label = "custom"
        )
        val edited = OnlineServiceSpec.withType(
            OnlineServiceSpec.withValue(loaded, "@dana2"),
            "home"
        )
        assertEquals(
            OnlineService(
                id = "s1",
                service = "Signal",
                uri = "@dana2",
                user = null,
                contexts = listOf("home"),
                pref = 1,
                label = "custom"
            ),
            edited
        )
        // The service name is editable separately (the link-resolver key).
        assertEquals(
            OnlineService(
                id = "s1",
                service = "Telegram",
                uri = "@dana2",
                user = null,
                contexts = listOf("home"),
                pref = 1,
                label = "custom"
            ),
            OnlineServiceSpec.withServiceName(edited, "Telegram")
        )
        // A row stored in `uri` stays in `uri` (no user-move).
        val uriRow = OnlineService(
            id = "s2",
            service = "Mastodon",
            uri = "https://mastodon.example/@dana"
        )
        assertEquals(
            OnlineService(id = "s2", service = "Mastodon", uri = "https://mastodon.example/@dana2"),
            OnlineServiceSpec.withValue(uriRow, "https://mastodon.example/@dana2")
        )
        assertEquals("work", OnlineServiceSpec.type(loaded))
        assertNull(OnlineServiceSpec.blank().contexts)

        assertPrefExclusive(
            OnlineServiceSpec,
            OnlineService(id = "s1", uri = "x", pref = 1),
            OnlineService(uri = "y"),
            OnlineService(uri = "z")
        )
    }

    // --- Issue #3889: LinkAwareOnlineServiceSpec ----------------------------

    private val linkTypes = listOf(
        LinkFieldType(
            id = "ig",
            name = "Instagram",
            protocol = "https://instagram.com/{value}",
            category = "social",
            position = 1
        ),
        LinkFieldType(
            id = "li",
            name = "LinkedIn",
            protocol = "https://www.linkedin.com/in/{value}",
            category = "social",
            position = 2
        ),
        LinkFieldType(
            id = "bsky",
            name = "BlueSky",
            protocol = "https://bsky.app/profile/{value}",
            category = "social",
            position = 3
        )
    )
    private val linkAware = LinkAwareOnlineServiceSpec(linkTypes)

    @Test
    fun `link aware spec reads uri first then falls back to user`() {
        assertEquals(
            "https://instagram.com/alice",
            linkAware.value(
                OnlineService(
                    service = "Instagram",
                    uri = "https://instagram.com/alice",
                    user = "alice"
                )
            )
        )
        assertEquals(
            "alice",
            linkAware.value(OnlineService(service = "Instagram", user = "alice"))
        )
        assertEquals(
            "alice",
            linkAware.value(OnlineService(service = "Instagram", uri = " ", user = "alice"))
        )
    }

    @Test
    fun `service first then a bare handle stores user`() {
        val row = linkAware.withValue(
            linkAware.withServiceName(linkAware.blank(), "Instagram"),
            "alice"
        )
        assertEquals(OnlineService(service = "Instagram", user = "alice"), row)
        assertNull(row.uri)
    }

    @Test
    fun `handle first then choosing a configured service moves it to user`() {
        val typed = linkAware.withValue(linkAware.blank(), "alice")
        assertEquals(OnlineService(uri = "alice"), typed)

        val moved = linkAware.withServiceName(typed, "Instagram")
        assertEquals(OnlineService(service = "Instagram", user = "alice"), moved)
        assertNull(moved.uri)

        // The legacy handle move needs a configured type; an unconfigured name only sets service.
        val unmoved = linkAware.withServiceName(typed, "Mastodon")
        assertEquals(OnlineService(service = "Mastodon", uri = "alice"), unmoved)
        assertNull(unmoved.user)
    }

    @Test
    fun `service without a configured type keeps a bare handle in uri`() {
        val row = linkAware.withValue(
            linkAware.withServiceName(linkAware.blank(), "Mastodon"),
            "alice@example.social"
        )
        assertEquals(
            OnlineService(service = "Mastodon", uri = "alice@example.social"),
            row
        )
        assertNull(row.user)
    }

    @Test
    fun `an absolute url is always stored in uri`() {
        val row = linkAware.withValue(
            linkAware.withServiceName(linkAware.blank(), "Instagram"),
            "https://instagram.com/alice"
        )
        assertEquals(
            OnlineService(service = "Instagram", uri = "https://instagram.com/alice"),
            row
        )
        assertNull(row.user)
    }

    @Test
    fun `a scheme-less url with a path is stored in uri before or after picking the service`() {
        val typedFirst = linkAware.withValue(
            linkAware.withServiceName(linkAware.blank(), "LinkedIn"),
            "linkedin.com/in/alice"
        )
        assertEquals(
            OnlineService(service = "LinkedIn", uri = "linkedin.com/in/alice"),
            typedFirst
        )
        assertNull(typedFirst.user)

        val serviceFirst = linkAware.withServiceName(
            linkAware.withValue(linkAware.blank(), "linkedin.com/in/alice"),
            "LinkedIn"
        )
        assertEquals(
            OnlineService(service = "LinkedIn", uri = "linkedin.com/in/alice"),
            serviceFirst
        )
        assertNull(serviceFirst.user)
    }

    @Test
    fun `a dotted handle without a path stays in user for a configured type`() {
        val row = linkAware.withValue(
            linkAware.withServiceName(linkAware.blank(), "BlueSky"),
            "alice.bsky.social"
        )
        assertEquals(
            OnlineService(service = "BlueSky", user = "alice.bsky.social"),
            row
        )
        assertNull(row.uri)
    }

    @Test
    fun `editing a legacy uri handle to a new bare handle moves it to user`() {
        val oldRow = OnlineService(service = "Instagram", uri = "alice")
        assertEquals(
            OnlineService(service = "Instagram", user = "bob"),
            linkAware.withValue(oldRow, "bob")
        )
    }

    @Test
    fun `replacing a url keeps a sibling user from a web row`() {
        val row = OnlineService(service = "X", uri = "https://x.com/alice", user = "alice")
        assertEquals(
            OnlineService(service = "X", uri = "https://x.com/bob", user = "alice"),
            linkAware.withValue(row, "https://x.com/bob")
        )
        assertEquals(
            OnlineService(service = "X", uri = "x.com/bob", user = "alice"),
            linkAware.withValue(row, "x.com/bob")
        )
    }

    @Test
    fun `clearing the value clears both uri and user`() {
        val row = OnlineService(service = "X", uri = "https://x.com/alice", user = "alice")
        assertEquals(
            OnlineService(service = "X", uri = null, user = null),
            linkAware.withValue(row, "")
        )
    }

    @Test
    fun `withServiceName moves only a blank-user bare legacy handle on a matching type`() {
        // A bare handle in uri moves when the chosen service matches a configured type.
        assertEquals(
            OnlineService(service = "Instagram", user = "@alice"),
            linkAware.withServiceName(OnlineService(uri = "@alice"), "Instagram")
        )
        // A row that already has a URL never moves.
        assertEquals(
            OnlineService(service = "Instagram", uri = "https://instagram.com/alice"),
            linkAware.withServiceName(
                OnlineService(uri = "https://instagram.com/alice"),
                "Instagram"
            )
        )
        // A scheme-less URL is a link, not a handle, and stays in uri.
        assertEquals(
            OnlineService(service = "LinkedIn", uri = "linkedin.com/in/alice"),
            linkAware.withServiceName(
                OnlineService(uri = "linkedin.com/in/alice"),
                "LinkedIn"
            )
        )
        // A user already present means there is no legacy handle to rescue.
        assertEquals(
            OnlineService(service = "Instagram", uri = "alice", user = "bob"),
            linkAware.withServiceName(
                OnlineService(uri = "alice", user = "bob"),
                "Instagram"
            )
        )
    }

    @Test
    fun `with no types loaded the link aware spec behaves like the existing spec`() {
        val noTypes = LinkAwareOnlineServiceSpec(emptyList())
        val legacyUser = OnlineService(service = "Instagram", user = "alice")
        assertEquals(
            OnlineServiceSpec.value(legacyUser),
            noTypes.value(legacyUser)
        )
        // Today's OnlineServiceSpec moves a user-only row to uri on edit.
        assertEquals(
            OnlineServiceSpec.withValue(legacyUser, "bob"),
            noTypes.withValue(legacyUser, "bob")
        )
        // And choosing a service never moves a legacy uri handle without a configured type.
        val legacyUri = OnlineService(uri = "alice")
        assertEquals(
            OnlineService(service = "Instagram", uri = "alice"),
            noTypes.withServiceName(legacyUri, "Instagram")
        )
        // A brand-new row's bare handle still goes to uri, as before.
        assertEquals(
            OnlineServiceSpec.withValue(OnlineService(), "alice"),
            noTypes.withValue(OnlineService(), "alice")
        )
        // Clearing a row that carries both a URL and a username follows the old spec exactly.
        val bothFields = OnlineService(
            service = "Instagram",
            uri = "https://instagram.com/alice",
            user = "alice"
        )
        assertEquals(
            OnlineService(service = "Instagram", uri = "", user = "alice"),
            noTypes.withValue(bothFields, "")
        )
        assertEquals(
            OnlineServiceSpec.withValue(bothFields, ""),
            noTypes.withValue(bothFields, "")
        )
        assertEquals(
            OnlineServiceSpec.withValue(bothFields, "https://instagram.com/bob"),
            noTypes.withValue(bothFields, "https://instagram.com/bob")
        )
        // Clearing a URL must not make a hidden username reappear in the editor.
        assertEquals("", noTypes.value(noTypes.withValue(bothFields, "")))
    }

    @Test
    fun `link aware spec delegates the rest of the editor contract`() {
        val loaded = OnlineService(
            id = "s1",
            service = "Instagram",
            user = "alice",
            contexts = listOf("work"),
            pref = 1,
            label = "custom"
        )
        assertEquals(OnlineServiceSpec.type(loaded), linkAware.type(loaded))
        assertEquals(
            OnlineServiceSpec.withType(loaded, "home"),
            linkAware.withType(loaded, "home")
        )
        assertEquals(OnlineServiceSpec.pref(loaded), linkAware.pref(loaded))
        assertEquals(OnlineServiceSpec.withPref(loaded, 2), linkAware.withPref(loaded, 2))
        assertEquals(OnlineServiceSpec.blank(), linkAware.blank())
        assertEquals(OnlineServiceSpec.typeOptions, linkAware.typeOptions)
        assertEquals(OnlineServiceSpec.keyboardType, linkAware.keyboardType)
        assertEquals(OnlineServiceSpec.itemLabel, linkAware.itemLabel)
        assertEquals(OnlineServiceSpec.supportsPref, linkAware.supportsPref)
        assertEquals(OnlineServiceSpec.supportsService, linkAware.supportsService)
        assertEquals(OnlineServiceSpec.serviceName(loaded), linkAware.serviceName(loaded))
        assertEquals(R.string.contact_online_service_handle_or_url, linkAware.valueLabel)
        assertEquals(R.string.contact_example_online_service_handle, linkAware.valueExample)
    }
}
