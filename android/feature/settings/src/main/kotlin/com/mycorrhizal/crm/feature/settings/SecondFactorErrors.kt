package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.network.ApiError

/**
 * The server asking for a second-factor code that was not sent (web parity
 * `isMissingFieldError(error, 'code')`).
 */
internal fun ApiError.isMissingCode(): Boolean = this is ApiError.Client && (
    (errorCode == "MISSING_FIELD" && details?.get("field") == "code") ||
        (
            reason?.code == ErrorReasonCode.VALIDATION_MISSING_FIELD &&
                reason?.params?.get("field") == "code"
            )
    )

/** The server rejecting the account password on a re-authentication. */
internal fun ApiError.isWrongPassword(): Boolean =
    this is ApiError.Client && reason?.code == ErrorReasonCode.ACCOUNT_CURRENT_PASSWORD_INCORRECT
