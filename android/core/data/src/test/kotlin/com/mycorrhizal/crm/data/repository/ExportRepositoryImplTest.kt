package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.model.LeftBehind
import com.mycorrhizal.crm.model.network.AccountBundleExport
import com.mycorrhizal.crm.model.network.ExportLossPreflightResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportRepositoryImplTest {

    private val apiClient = mockk<ApiClient>()
    private val repository = ExportRepositoryImpl(apiClient)

    @Test
    fun `exportDataCsv maps the bytes through`() = runTest {
        val bytes = byteArrayOf(1, 2, 3)
        coEvery { apiClient.exportDataCsv() } returns Result.success(bytes)

        val result = repository.exportDataCsv()

        assertTrue(result.isSuccess)
        assertArrayEquals(bytes, result.getOrThrow())
    }

    @Test
    fun `exportContactsVcf forwards the selective-export params`() = runTest {
        coEvery {
            apiClient.exportAllContactsVcf(
                version = 3,
                sections = listOf("emails"),
                includeSensitive = true
            )
        } returns Result.success(byteArrayOf(9))

        val result = repository.exportContactsVcf(3, listOf("emails"), true)

        assertTrue(result.isSuccess)
        assertArrayEquals(byteArrayOf(9), result.getOrThrow())
    }

    @Test
    fun `preflight maps the loss report through`() = runTest {
        val report = ExportLossPreflightResponse(format = "vcard4", contactCount = 2)
        coEvery {
            apiClient.exportPreflight("vcard4", listOf("emails"), false)
        } returns Result.success(report)

        val result = repository.preflight("vcard4", listOf("emails"), false)

        assertTrue(result.isSuccess)
        assertEquals(report, result.getOrThrow())
    }

    @Test
    fun `exportAuditLogCsv passes an api failure through`() = runTest {
        val failure = ApiError.Server(500, "boom")
        coEvery { apiClient.exportAuditLogCsv() } returns Result.failure(failure)

        val result = repository.exportAuditLogCsv()

        assertTrue(result.isFailure)
        assertEquals(failure, result.exceptionOrNull())
    }

    @Test
    fun `exportAccountBundle returns the bundle bytes`() = runTest {
        val bytes = byteArrayOf(4, 5)
        coEvery { apiClient.exportAccountBundle() } returns
            Result.success(AccountBundleExport(bytes, LeftBehind()))

        assertArrayEquals(bytes, repository.exportAccountBundle().getOrThrow())
    }
}
