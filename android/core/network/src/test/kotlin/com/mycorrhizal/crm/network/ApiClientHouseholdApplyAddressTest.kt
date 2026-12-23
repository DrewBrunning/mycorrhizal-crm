package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressInput
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.HouseholdApplyModes
import com.mycorrhizal.crm.model.network.HouseholdApplyOutcomes
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Issue #3853: Android client for POST /households/{id}/apply-address. */
class ApiClientHouseholdApplyAddressTest {

    private lateinit var server: MockWebServer
    private lateinit var client: ApiClient

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(
                BaseUrlInterceptor(BaseUrlProvider { server.url("/").toString().trimEnd('/') })
            )
            .build()
        client = ApiClient(okHttp, Moshi.Builder().add(KotlinJsonAdapterFactory()).build())
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    @Test
    fun `applyHouseholdAddress posts the mode dry_run and acknowledge flags and parses outcomes`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "dry_run": false,
                      "mode": "replace_home",
                      "sensitive_source": {"triggered": true, "member_vcard_uids": ["u1"]},
                      "members": [
                        {"member_vcard_uid": "u1", "outcome": "added", "revision": "r1"},
                        {
                          "member_vcard_uid": "u2",
                          "outcome": "replaced",
                          "revision": "r2",
                          "previous_address": {
                            "components": [{"kind": "locality", "value": "Leeds"}]
                          }
                        },
                        {
                          "member_vcard_uid": "u3",
                          "outcome": "skipped_stale",
                          "revision": "r3"
                        },
                        {
                          "member_vcard_uid": "u4",
                          "outcome": "failed",
                          "revision": "r4",
                          "reason_code": "validation_invalid"
                        }
                      ]
                    }
                    """.trimIndent()
                )
            )

            val response = client.applyHouseholdAddress(
                "h1",
                ApplyHouseholdAddressInput(
                    mode = HouseholdApplyModes.REPLACE_HOME,
                    dryRun = false,
                    acknowledgeSensitive = true,
                    memberRevisions = mapOf("u1" to "r1", "u2" to "r2")
                )
            ).getOrThrow()

            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/households/h1/apply-address", request.path)
            val body = request.body.readUtf8()
            assertTrue(body, body.contains(""""mode":"replace_home""""))
            assertTrue(body, body.contains(""""dry_run":false"""))
            assertTrue(body, body.contains(""""acknowledge_sensitive":true"""))
            assertTrue(
                body,
                body.contains(""""member_revisions":{"u1":"r1","u2":"r2"}""")
            )
            assertTrue(body, !body.contains("member_vcard_uids"))

            assertEquals(false, response.dryRun)
            assertEquals(HouseholdApplyModes.REPLACE_HOME, response.mode)
            assertTrue(response.sensitiveSource.triggered)
            assertEquals(listOf("u1"), response.sensitiveSource.memberVCardUids)
            assertEquals(4, response.members.size)
            assertEquals(HouseholdApplyOutcomes.ADDED, response.members[0].outcome)
            assertEquals("r1", response.members[0].revision)
            assertNull(response.members[0].previousAddress)
            assertEquals(HouseholdApplyOutcomes.REPLACED, response.members[1].outcome)
            assertEquals("Leeds", response.members[1].previousAddress?.components?.single()?.value)
            assertEquals(HouseholdApplyOutcomes.SKIPPED_STALE, response.members[2].outcome)
            assertEquals(HouseholdApplyOutcomes.FAILED, response.members[3].outcome)
            assertEquals("validation_invalid", response.members[3].reasonCode)
        }

    @Test
    fun `applyHouseholdAddress dry run parses preview outcomes and sensitive source`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "dry_run": true,
                      "mode": "fill_empty",
                      "sensitive_source": {"triggered": false, "member_vcard_uids": []},
                      "members": [
                        {"member_vcard_uid": "u1", "outcome": "added", "revision": "r1"},
                        {"member_vcard_uid": "u2", "outcome": "skipped_has_home", "revision": "r2"}
                      ]
                    }
                    """.trimIndent()
                )
            )

            val response = client.applyHouseholdAddress(
                "h1",
                ApplyHouseholdAddressInput(dryRun = true)
            ).getOrThrow()

            val request = server.takeRequest()
            val body = request.body.readUtf8()
            assertTrue(body, !body.contains("member_revisions"))

            assertEquals(true, response.dryRun)
            assertEquals(HouseholdApplyModes.FILL_EMPTY, response.mode)
            assertEquals(false, response.sensitiveSource.triggered)
            assertEquals(
                listOf(HouseholdApplyOutcomes.ADDED, HouseholdApplyOutcomes.SKIPPED_HAS_HOME),
                response.members.map { it.outcome }
            )
        }

    @Test
    fun `applyHouseholdAddress propagates the 409 sensitive source reason`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(409).setBody(
                """
                {
                  "error": {
                    "code": "CONFLICT",
                    "message": "Applying this household address would replace or copy a private or secret address",
                    "reason_code": "household_address_sensitive_source",
                    "details": {"member_vcard_uids": ["u1"]}
                  },
                  "request_id": "req-1"
                }
                """.trimIndent()
            )
        )

        val error = client.applyHouseholdAddress(
            "h1",
            ApplyHouseholdAddressInput(dryRun = false)
        ).exceptionOrNull() as ApiError.Client

        assertEquals(409, error.code)
        assertEquals(
            ErrorReason(ErrorReasonCode.HOUSEHOLD_ADDRESS_SENSITIVE_SOURCE, emptyMap()),
            error.reason
        )
        assertEquals(listOf("u1"), error.details?.get("member_vcard_uids"))
    }
}
