package com.mycorrhizal.crm.model.network

import com.mycorrhizal.crm.model.LeftBehind

/** `GET /export/account`: the bundle exactly as sent, and what the server left out of it. */
class AccountBundleExport(val bytes: ByteArray, val leftBehind: LeftBehind)
