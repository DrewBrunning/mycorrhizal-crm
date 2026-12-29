package com.mycorrhizal.crm.model.network

import com.mycorrhizal.crm.model.MoshiProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Issue #4377: a [RawJson] property goes into the body as the JSON it already is. */
class RawJsonTest {

    private val adapter = MoshiProvider.get().adapter(DeleteAccountRequest::class.java)

    private fun request(assertion: String?) =
        DeleteAccountRequest(null, null, null, null, null, assertion)

    @Test
    fun `the value is written as given, not as a string`() {
        val assertion = """{"id":"abc","n":7}"""

        assertEquals("""{"assertion":$assertion}""", adapter.toJson(request(assertion)))
    }

    @Test
    fun `an absent value is left out`() {
        assertEquals("{}", adapter.toJson(request(null)))
    }

    @Test
    fun `reading gives back the JSON text`() {
        assertEquals(
            """{"id":"abc"}""",
            adapter.fromJson("""{"assertion":{"id":"abc"}}""")?.assertion
        )
        assertNull(adapter.fromJson("""{"current_password":null}""")?.assertion)
    }
}
