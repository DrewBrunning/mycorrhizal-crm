package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.model.network.AdminUser
import com.mycorrhizal.crm.model.network.AdminUserCreateInput
import com.mycorrhizal.crm.model.network.AdminUserUpdateInput
import com.mycorrhizal.crm.model.network.AdminUsersListResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserManagementRepositoryImplTest {

    private val apiClient = mockk<ApiClient>()
    private val repository = UserManagementRepositoryImpl(apiClient)

    @Test
    fun `resetTwoFactor delegates to the api client with the same id`() = runTest {
        val bob = AdminUser(id = 7, username = "bob", email = "bob@example.com")
        coEvery { apiClient.resetUserTwoFactor(7) } returns Result.success(bob)

        val result = repository.resetTwoFactor(7)

        assertEquals(bob, result.getOrThrow())
        coVerify(exactly = 1) { apiClient.resetUserTwoFactor(7) }
    }

    @Test
    fun `resetTwoFactor passes the api failure through unchanged`() = runTest {
        val failure = ApiError.Client(404, "User not found")
        coEvery { apiClient.resetUserTwoFactor(9) } returns Result.failure(failure)

        val result = repository.resetTwoFactor(9)

        assertTrue(result.isFailure)
        assertEquals(failure, result.exceptionOrNull())
    }

    @Test
    fun `list maps the admin-user page through`() = runTest {
        coEvery { apiClient.listUsers(page = 2, limit = 10) } returns Result.success(
            AdminUsersListResponse(users = listOf(AdminUser(id = 1)), total = 1)
        )

        val result = repository.list(page = 2, limit = 10)

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().total)
        assertEquals(1, result.getOrThrow().users.single().id)
    }

    @Test
    fun `create maps the created admin user through`() = runTest {
        val input = AdminUserCreateInput(
            username = "bob",
            email = "bob@example.com",
            password = "pw"
        )
        coEvery { apiClient.createUser(input) } returns Result.success(AdminUser(id = 8))

        val result = repository.create(input)

        assertTrue(result.isSuccess)
        assertEquals(8, result.getOrThrow().id)
    }

    @Test
    fun `update maps the updated admin user through`() = runTest {
        val input = AdminUserUpdateInput(username = "bobby")
        coEvery { apiClient.updateUser(8, input) } returns Result.success(
            AdminUser(id = 8, username = "bobby")
        )

        val result = repository.update(8, input)

        assertTrue(result.isSuccess)
        assertEquals("bobby", result.getOrThrow().username)
    }

    @Test
    fun `delete maps success and forwards the id`() = runTest {
        coEvery { apiClient.deleteUser(8) } returns Result.success(Unit)

        val result = repository.delete(8)

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { apiClient.deleteUser(8) }
    }

    @Test
    fun `list passes an api failure through`() = runTest {
        val failure = ApiError.Client(403, "Admin only")
        coEvery { apiClient.listUsers(page = 1, limit = 100) } returns Result.failure(failure)

        val result = repository.list(page = 1, limit = 100)

        assertTrue(result.isFailure)
        assertEquals(failure, result.exceptionOrNull())
    }
}
