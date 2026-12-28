package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentState
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.NetworkFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QueueRowCodecTest {

    private val codec = QueueRowCodec(NetworkFactory.moshi())

    @Test
    fun `contacts survive storage, and unreadable ones are none`() {
        val contacts = listOf(UnsentContact(1, "Ann"), UnsentContact(2, null))

        assertEquals(contacts, codec.contacts(codec.contacts(contacts)))
        assertEquals(emptyList<UnsentContact>(), codec.contacts("not json"))
    }

    @Test
    fun `field reasons survive storage`() {
        val fields = mapOf("content" to ErrorReason("too_long", mapOf("max" to 5.0)))
        val error = ApiError.Client(400, "bad", fieldReasons = fields)

        val read = codec.failure(codec.failure(error)) as ApiError.Client

        assertEquals(fields, read.fieldReasons)
        assertNull(read.reason)
    }

    @Test
    fun `a stale revision stays a stale revision`() {
        val error = ApiError.PreconditionFailed("changed", ErrorReason("stale", emptyMap()))

        val read = codec.failure(codec.failure(error)) as ApiError.PreconditionFailed

        assertEquals(error.reason, read.reason)
    }

    @Test
    fun `a failure without a status or that cannot be read is not a refusal code`() {
        assertTrue(codec.failure(codec.failure(ApiError.Parse("x"))) is ApiError.Unknown)
        assertNull(codec.failure("not json"))
        assertNull(codec.failure(null as String?))
    }

    @Test
    fun `a row this build cannot read is not shown`() {
        assertNull(codec.item(pendingWrite().copy(kind = "call")))
        assertNull(codec.item(pendingWrite().copy(state = "parked")))
        assertNull(codec.item(pendingWrite().copy(body = "not json")))
    }

    @Test
    fun `a row being sent is shown as pending`() {
        val item = codec.item(
            pendingWrite(state = PendingWriteState.SENDING).copy(firstSentAt = 1)
        )!!

        assertEquals(UnsentState.PENDING, item.state)
        assertEquals(false, item.neverSent)
        assertEquals(false, item.canRetryFailure)
        assertEquals(
            UnsentState.NEEDS_REVIEW,
            codec.item(pendingWrite(state = PendingWriteState.NEEDS_REVIEW))!!.state
        )
    }

    @Test
    fun `a stored refusal carries no placeholder text for the UI to show`() {
        val codec = QueueRowCodec(com.mycorrhizal.crm.network.NetworkFactory.moshi())
        listOf(
            com.mycorrhizal.crm.network.ApiError.Client(400, "server words"),
            com.mycorrhizal.crm.network.ApiError.PreconditionFailed("server words")
        ).forEach { error ->
            val restored = codec.failure(codec.failure(error))
            val body = (restored as? com.mycorrhizal.crm.network.ApiError.Client)?.body
                ?: (restored as com.mycorrhizal.crm.network.ApiError.PreconditionFailed).body
            assertEquals("", body)
        }
    }
}
