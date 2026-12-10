package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.model.network.AttachmentListResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentRepositoryImplTest {

    private val apiClient = mockk<ApiClient>()
    private val repository = AttachmentRepositoryImpl(apiClient)

    @Test
    fun `list maps the attachment envelope through`() = runTest {
        coEvery { apiClient.listContactAttachments(7) } returns Result.success(
            AttachmentListResponse(total = 2)
        )

        val result = repository.list(7)

        assertTrue(result.isSuccess)
        assertEquals(2, result.getOrThrow().total)
    }

    @Test
    fun `upload forwards the file metadata and bytes`() = runTest {
        val bytes = byteArrayOf(4, 5)
        coEvery {
            apiClient.uploadContactAttachment(7, "a.pdf", "application/pdf", bytes)
        } returns Result.success(Unit)

        val result = repository.upload(7, "a.pdf", "application/pdf", bytes)

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) {
            apiClient.uploadContactAttachment(7, "a.pdf", "application/pdf", bytes)
        }
    }

    @Test
    fun `download maps the raw bytes through`() = runTest {
        coEvery { apiClient.downloadAttachment(9) } returns Result.success(byteArrayOf(1, 2))

        val result = repository.download(9)

        assertTrue(result.isSuccess)
        assertArrayEquals(byteArrayOf(1, 2), result.getOrThrow())
    }

    @Test
    fun `delete passes an api failure through`() = runTest {
        val failure = ApiError.Client(404, "Attachment not found")
        coEvery { apiClient.deleteAttachment(9) } returns Result.failure(failure)

        val result = repository.delete(9)

        assertTrue(result.isFailure)
        assertEquals(failure, result.exceptionOrNull())
    }
}
