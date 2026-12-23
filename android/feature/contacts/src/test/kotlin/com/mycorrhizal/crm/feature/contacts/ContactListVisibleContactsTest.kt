package com.mycorrhizal.crm.feature.contacts

import com.mycorrhizal.crm.model.network.ContactCounts
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.SearchContactHit
import com.mycorrhizal.crm.model.network.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Issue #3647: `GET /contacts?search=` does not search custom-field values, so a contact that
 * matches only by one used to be missing from the list. [visibleContacts] adds those hits from
 * `GET /search` to the rows the list loaded, and nothing else.
 */
class ContactListVisibleContactsTest {

    private val ada = ContactSummary(id = 1, uid = "u1", firstname = "Ada", lastname = "Lovelace")
    private val zed = ContactSummary(id = 3, uid = "u3", firstname = "Zed", lastname = "Young")

    private fun customFieldHit(
        id: Int = 2,
        first: String = "Quinn",
        last: String = "Quokka",
        sensitivity: String = "normal",
        archived: Boolean = false,
        favorite: Boolean = false,
        email: String? = null
    ) = SearchContactHit(
        id = id,
        uid = "u$id",
        firstname = first,
        lastname = last,
        matchedOn = listOf("custom_field"),
        matchedField = "Hobby",
        matchedFieldSensitivity = sensitivity,
        excerpt = "Met through the club",
        archived = archived,
        isFavorite = favorite,
        primaryEmail = email
    )

    private fun state(
        hits: List<SearchContactHit>,
        loaded: List<ContactSummary> = listOf(ada, zed),
        query: String = "club",
        configure: ContactListUiState.() -> ContactListUiState = { this }
    ) = ContactListUiState(
        contacts = loaded,
        searchQuery = query,
        searchResult = SearchResult(query = query, contacts = hits)
    ).configure()

    @Test
    fun `a custom-field-only hit is listed in name order`() {
        val visible = state(listOf(customFieldHit())).visibleContacts()

        assertEquals(listOf(1, 2, 3), visible.map { it.id })
        assertEquals("Quinn Quokka", visible[1].displayName)
    }

    @Test
    fun `a hit the list already loaded is not duplicated`() {
        val visible = state(listOf(customFieldHit(id = 1))).visibleContacts()

        assertEquals(listOf(1, 3), visible.map { it.id })
    }

    @Test
    fun `a hit with no displayable custom-field match is not added`() {
        val nameOnly = customFieldHit().copy(matchedField = null, matchedOn = listOf("name"))

        assertEquals(listOf(1, 3), state(listOf(nameOnly)).visibleContacts().map { it.id })
    }

    @Test
    fun `a secret match is never added`() {
        val secret = customFieldHit(sensitivity = "secret")

        assertEquals(listOf(1, 3), state(listOf(secret)).visibleContacts().map { it.id })
    }

    @Test
    fun `hits for a different query than the box are ignored`() {
        val stale = state(listOf(customFieldHit())) { copy(searchQuery = "clubhouse") }

        assertEquals(listOf(1, 3), stale.visibleContacts().map { it.id })
    }

    @Test
    fun `no extra rows without a search query`() {
        val idle = state(listOf(customFieldHit()), query = "")

        assertEquals(listOf(1, 3), idle.visibleContacts().map { it.id })
    }

    @Test
    fun `archived hits stay out unless archived contacts are shown`() {
        val archived = customFieldHit(archived = true)

        assertEquals(listOf(1, 3), state(listOf(archived)).visibleContacts().map { it.id })
        val shown = state(listOf(archived)) { copy(includeArchived = true) }
        assertEquals(listOf(1, 2, 3), shown.visibleContacts().map { it.id })
    }

    @Test
    fun `filters the hit cannot be evaluated against suppress extra rows`() {
        val hit = listOf(customFieldHit(favorite = true, email = "q@example.com"))

        val circle = state(hit) { copy(circleFilter = "Family") }
        assertEquals(listOf(1, 3), circle.visibleContacts().map { it.id })

        val favoritesOnly = state(listOf(customFieldHit())) { copy(includeFavorites = true) }
        assertEquals(listOf(1, 3), favoritesOnly.visibleContacts().map { it.id })
        val favoriteHit = state(hit) { copy(includeFavorites = true) }
        assertEquals(listOf(1, 2, 3), favoriteHit.visibleContacts().map { it.id })

        val needsInfo = state(listOf(customFieldHit())) { copy(hasContactInfo = true) }
        assertEquals(listOf(1, 3), needsInfo.visibleContacts().map { it.id })
        val hasInfo = state(hit) { copy(hasContactInfo = true) }
        assertEquals(listOf(1, 2, 3), hasInfo.visibleContacts().map { it.id })
    }

    @Test
    fun `under a non-name sort the extra rows go after the loaded ones`() {
        val byRecent = state(listOf(customFieldHit())) { copy(sort = ContactSort.RECENTLY_ADDED) }

        assertEquals(listOf(1, 3, 2), byRecent.visibleContacts().map { it.id })
    }

    // --- Issue #3734: quick-filter chip counts include custom-field-only hits ---

    @Test
    fun `effective counts add custom-field-only hits to all three totals`() {
        val hit = customFieldHit(favorite = true, email = "quinn@example.com")
        val withCounts = state(listOf(hit)) {
            copy(counts = ContactCounts(all = 2, favorites = 0, hasContactInfo = 0))
        }

        assertEquals(
            ContactCounts(all = 3, favorites = 1, hasContactInfo = 1),
            withCounts.effectiveCounts()
        )
    }

    @Test
    fun `effective counts are the scope totals regardless of the selected quick-filter lens`() {
        val hit = customFieldHit(favorite = true, email = "quinn@example.com")
        val withLens = state(listOf(hit)) {
            copy(
                includeFavorites = true,
                hasContactInfo = true,
                counts = ContactCounts(all = 2, favorites = 0, hasContactInfo = 0)
            )
        }

        assertEquals(
            ContactCounts(all = 3, favorites = 1, hasContactInfo = 1),
            withLens.effectiveCounts()
        )
    }

    @Test
    fun `effective counts only add hits that qualify for the current scope`() {
        val base = ContactCounts(all = 2, favorites = 0, hasContactInfo = 0)
        val archivedHit = customFieldHit(
            id = 4,
            archived = true,
            favorite = true,
            email = "a@example.com"
        )
        val scope = state(
            listOf(
                archivedHit,
                customFieldHit(id = 1, favorite = true, email = "a@example.com"),
                customFieldHit(
                    id = 5,
                    sensitivity = "secret",
                    favorite = true,
                    email = "a@example.com"
                )
            )
        ) { copy(counts = base) }

        assertEquals(base, scope.effectiveCounts())
        assertEquals(
            ContactCounts(all = 3, favorites = 1, hasContactInfo = 1),
            scope.copy(includeArchived = true).effectiveCounts()
        )
        assertEquals(
            base,
            scope.copy(includeArchived = true, circleFilter = "Family").effectiveCounts()
        )
        assertEquals(
            base,
            scope.copy(includeArchived = true, searchQuery = "clubhouse").effectiveCounts()
        )
    }

    @Test
    fun `effective counts stay null when the server totals are unavailable`() {
        assertNull(state(listOf(customFieldHit())).effectiveCounts())
    }
}
