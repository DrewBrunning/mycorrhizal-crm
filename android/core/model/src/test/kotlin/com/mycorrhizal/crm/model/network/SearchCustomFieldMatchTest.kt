package com.mycorrhizal.crm.model.network

import com.squareup.moshi.Moshi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #3360 / backend #3158: which custom field a search hit matched, and what may be shown of it. */
class SearchCustomFieldMatchTest {
    private val moshi = Moshi.Builder().build()

    private fun decode(json: String) = moshi.adapter(SearchResult::class.java).fromJson(json)!!

    @Test
    fun `an older server payload without the new fields decodes and shows nothing`() {
        val result = decode(
            """{"query":"x","contacts":[{"id":1,"matched_on":["name"]}],""" +
                """"entities":[{"id":"e1","kind":"pet","name":"Rex","sensitivity":"normal"}]}"""
        )
        assertNull(result.contacts[0].matchedField)
        assertNull(result.contacts[0].excerpt)
        assertNull(result.contacts[0].customFieldMatch())
        assertNull(result.entities[0].customFieldMatch())
        assertTrue(result.customFieldMatchByContactId().isEmpty())
    }

    // #3647: the hit's identity fields become a list row for a custom-field-only match.
    @Test
    fun `a hit decodes into a contact summary`() {
        val hit = decode(
            """{"contacts":[{"id":4,"uid":"u4","firstname":"Quinn","lastname":"Quokka",""" +
                """"fn":"Quinn Quokka","primary_email":"q@example.com","primary_phone":"+1 555",""" +
                """"org":"Burrow","archived":true,"is_favorite":true,"matched_on":["custom_field"]}]}"""
        ).contacts.single()

        val row = hit.toSummary()

        assertEquals(4, row.id)
        assertEquals("u4", row.uid)
        assertEquals("Quinn Quokka", row.displayName)
        assertEquals("q@example.com", row.primaryEmail)
        assertEquals("+1 555", row.primaryPhone)
        assertEquals("Burrow", row.org)
        assertTrue(row.archived)
        assertTrue(row.isFavorite)
    }

    @Test
    fun `a normal match decodes with its label and excerpt`() {
        val result = decode(
            """{"contacts":[{"id":1,"matched_on":["custom_field"],"matched_field":"School",""" +
                """"matched_field_sensitivity":"normal","excerpt":"Hogwarts"}],""" +
                """"entities":[{"id":"e1","kind":"pet","name":"Rex","matched_field":"Breed",""" +
                """"matched_field_sensitivity":"normal","excerpt":"Corgi"}]}"""
        )
        assertEquals(CustomFieldMatch("School", "Hogwarts"), result.contacts[0].customFieldMatch())
        assertEquals(CustomFieldMatch("Breed", "Corgi"), result.entities[0].customFieldMatch())
        assertEquals(
            mapOf(1 to CustomFieldMatch("School", "Hogwarts")),
            result.customFieldMatchByContactId()
        )
    }

    @Test
    fun `a private match keeps the label and drops any excerpt`() {
        val hit = SearchContactHit(
            id = 1,
            matchedField = "Diet",
            matchedFieldSensitivity = "private",
            excerpt = "leaked"
        )
        assertEquals(CustomFieldMatch("Diet", null), hit.customFieldMatch())
    }

    @Test
    fun `a missing or unknown sensitivity is treated as label only`() {
        assertEquals(
            CustomFieldMatch("Diet", null),
            SearchContactHit(id = 1, matchedField = "Diet", excerpt = "x").customFieldMatch()
        )
        assertEquals(
            CustomFieldMatch("Diet", null),
            SearchContactHit(
                id = 1,
                matchedField = "Diet",
                matchedFieldSensitivity = "future",
                excerpt = "x"
            ).customFieldMatch()
        )
    }

    @Test
    fun `a secret match never surfaces even if a server sent it`() {
        val hit = SearchContactHit(
            id = 1,
            matchedField = "PIN",
            matchedFieldSensitivity = "secret",
            excerpt = "1234"
        )
        assertNull(hit.customFieldMatch())
        assertNull(
            SearchEntityHit(
                id = "e",
                matchedField = "PIN",
                matchedFieldSensitivity = "secret",
                excerpt = "1234"
            ).customFieldMatch()
        )
        assertTrue(SearchResult(contacts = listOf(hit)).customFieldMatchByContactId().isEmpty())
    }

    @Test
    fun `a blank label or blank excerpt is not shown`() {
        assertNull(SearchContactHit(id = 1, matchedField = "  ", excerpt = "x").customFieldMatch())
        assertEquals(
            CustomFieldMatch("School", null),
            SearchContactHit(
                id = 1,
                matchedField = "School",
                matchedFieldSensitivity = "normal",
                excerpt = " "
            ).customFieldMatch()
        )
    }

    @Test
    fun `a hit without an id cannot be attached to a row`() {
        val result = SearchResult(
            contacts = listOf(
                SearchContactHit(matchedField = "School", matchedFieldSensitivity = "normal")
            )
        )
        assertTrue(result.customFieldMatchByContactId().isEmpty())
    }
}
