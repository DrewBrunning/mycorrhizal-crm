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
