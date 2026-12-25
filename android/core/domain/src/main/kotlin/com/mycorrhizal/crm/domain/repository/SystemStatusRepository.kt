package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.SystemStatusResponse

/**
 * Issue #3903: the admin system-status snapshot, mirroring web's `getSystemStatus`.
 * Admin-only, read-only and not cached: each call reads the current operational state.
 */
interface SystemStatusRepository {
    suspend fun get(): Result<SystemStatusResponse>
}
