package com.mycorrhizal.crm.feature.settings

import android.content.Context
import androidx.annotation.StringRes
import com.mycorrhizal.crm.data.passkey.PasskeyCredentialClient
import com.mycorrhizal.crm.data.passkey.PasskeyResult
import com.mycorrhizal.crm.domain.repository.PasskeyRepository
import com.mycorrhizal.crm.domain.repository.SecondFactorProof
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import com.mycorrhizal.crm.ui.R

/** How an attempt to prove the second factor with one of the account's passkeys ended. */
internal sealed interface PasskeyProofOutcome {
    data class Proven(val proof: SecondFactorProof.Assertion) : PasskeyProofOutcome

    /** The user closed the prompt: nothing to say, and nothing to send. */
    data object Cancelled : PasskeyProofOutcome

    /** The server gave no options. */
    data class Refused(val error: ApiError) : PasskeyProofOutcome

    /** The device could not do it; [messageRes] says why. */
    data class Failed(@StringRes val messageRes: Int) : PasskeyProofOutcome
}

/** A server from before passkeys answers 404 for the passkey list: it has none. */
internal fun ApiError.isNotFound(): Boolean = this is ApiError.Client && code == 404

/**
 * The proof ceremony every screen that asks for a second factor shares (issues #1337, #4377, #4378):
 * options from `webauthn/assert/begin`, then the platform prompt on [context] (an Activity).
 */
internal suspend fun provePasskey(
    repository: PasskeyRepository,
    client: PasskeyCredentialClient,
    context: Context
): PasskeyProofOutcome {
    val options = repository.beginProof().getOrElse {
        return PasskeyProofOutcome.Refused(it.toApiError())
    }
    return when (val ceremony = client.getPasskey(context, options)) {
        is PasskeyResult.Success ->
            PasskeyProofOutcome.Proven(SecondFactorProof.Assertion(ceremony.json))

        PasskeyResult.Cancelled -> PasskeyProofOutcome.Cancelled

        PasskeyResult.NoMatchingPasskey ->
            PasskeyProofOutcome.Failed(R.string.settings_passkeys_no_other_here)

        PasskeyResult.NotAssociated ->
            PasskeyProofOutcome.Failed(R.string.settings_passkeys_not_associated)

        PasskeyResult.NoProvider ->
            PasskeyProofOutcome.Failed(R.string.settings_passkeys_no_provider)

        PasskeyResult.AlreadyRegistered, is PasskeyResult.Failed ->
            PasskeyProofOutcome.Failed(R.string.settings_passkeys_invalid_proof)
    }
}
