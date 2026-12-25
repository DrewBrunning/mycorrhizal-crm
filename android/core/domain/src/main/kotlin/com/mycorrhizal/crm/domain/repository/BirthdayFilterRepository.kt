package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.BirthdayFilter

/**
 * Issue #3899 (web parity: `frontend/src/api/birthdayFilter.ts`): the account's birthday
 * filter. [get] reads the stored filter; [save] replaces it and returns what the server stored.
 */
interface BirthdayFilterRepository {
    suspend fun get(): Result<BirthdayFilter>

    suspend fun save(filter: BirthdayFilter): Result<BirthdayFilter>
}
