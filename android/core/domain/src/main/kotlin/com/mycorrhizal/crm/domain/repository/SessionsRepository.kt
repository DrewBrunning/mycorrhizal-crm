package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.SessionInfo

/**
 * Issue #3896 (web parity: `frontend/src/api/sessions.ts` + `SessionsSettings.tsx`):
 * the account's active server-side sessions. [revoke] ends one session; [revokeOthers]
 * ends every session except the current one and returns how many were revoked.
 */
interface SessionsRepository {
    suspend fun list(): Result<List<SessionInfo>>
    suspend fun revoke(id: String): Result<Unit>
    suspend fun revokeOthers(): Result<Int>
}
