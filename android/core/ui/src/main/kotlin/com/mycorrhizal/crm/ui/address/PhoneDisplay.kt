package com.mycorrhizal.crm.ui.address

import android.telephony.PhoneNumberUtils
import java.util.Locale

/**
 * Display-only phone formatting (#3205) through the platform's [PhoneNumberUtils]: no extra
 * dependency. Only `+`-prefixed numbers are formatted; a null or unchanged platform result, or
 * any other number, shows exactly as typed. `tel:` links and copy keep the stored value.
 */
object PhoneDisplay {
    fun format(number: String, regionIso: String = Locale.getDefault().country): String {
        if (!number.trim().startsWith("+")) return number
        val formatted = runCatching {
            PhoneNumberUtils.formatNumber(number.trim(), regionIso.ifBlank { Locale.US.country })
        }.getOrNull()
        return if (formatted.isNullOrBlank() || formatted == number.trim()) number else formatted
    }
}
