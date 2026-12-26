package com.mycorrhizal.crm.di

import com.mycorrhizal.crm.OidcReauthCoordinator
import com.mycorrhizal.crm.domain.repository.OidcReauthRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Issues #4028/#4051: bind the app-scoped fresh OIDC re-authentication coordinator. */
@Module
@InstallIn(SingletonComponent::class)
abstract class OidcReauthModule {
    @Binds
    @Singleton
    abstract fun bindOidcReauthRepository(coordinator: OidcReauthCoordinator): OidcReauthRepository
}
