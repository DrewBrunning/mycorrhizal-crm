package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.OidcReauthCallback
import com.mycorrhizal.crm.domain.repository.OidcReauthCallbackOutcome
import com.mycorrhizal.crm.domain.repository.OidcReauthProof
import com.mycorrhizal.crm.domain.repository.OidcReauthRepository
import com.mycorrhizal.crm.domain.repository.OidcReauthStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Issues #4028/#4051: a scriptable in-memory [OidcReauthRepository] for the
 * delete-account screen/view-model tests. The real state binding and PKCE
 * checks are covered by `OidcReauthCoordinatorTest`.
 */
internal class FakeOidcReauthRepository : OidcReauthRepository {
    override val status = MutableStateFlow(OidcReauthStatus.Idle)

    var startResult: Result<String> = Result.success(AUTHORIZATION_URL)
    var startGate: CompletableDeferred<Unit>? = null
    var startCount = 0
        private set
    var invalidateCount = 0
        private set

    val clearedProfiles = mutableListOf<String?>()

    private var proofValue: OidcReauthProof? = null

    override suspend fun refresh() {
        status.value = when {
            proofValue != null -> OidcReauthStatus.Confirmed
            status.value == OidcReauthStatus.Failed -> OidcReauthStatus.Failed
            else -> OidcReauthStatus.Idle
        }
    }

    override suspend fun start(): Result<String> {
        startCount++
        startGate?.await()
        return startResult.fold(
            onSuccess = { url ->
                status.value = OidcReauthStatus.Awaiting
                Result.success(url)
            },
            onFailure = { Result.failure(it) }
        )
    }

    override suspend fun onCallback(result: OidcReauthCallback): OidcReauthCallbackOutcome =
        OidcReauthCallbackOutcome.Ignored

    fun confirm(proof: String = PROOF, verifier: String = VERIFIER) {
        proofValue = OidcReauthProof(proof, verifier)
        status.value = OidcReauthStatus.Confirmed
    }

    fun fail() {
        proofValue = null
        status.value = OidcReauthStatus.Failed
    }

    override suspend fun proof(): OidcReauthProof? = proofValue

    override suspend fun invalidateProof() {
        invalidateCount++
        proofValue = null
        status.value = OidcReauthStatus.Idle
    }

    override suspend fun clear(profileId: String?) {
        clearedProfiles += profileId
        proofValue = null
        status.value = OidcReauthStatus.Idle
    }

    companion object {
        const val PROOF = "reauth-proof"
        const val VERIFIER = "pkce-verifier"
        const val AUTHORIZATION_URL = "https://idp.example.com/auth?state=state-1"
    }
}
