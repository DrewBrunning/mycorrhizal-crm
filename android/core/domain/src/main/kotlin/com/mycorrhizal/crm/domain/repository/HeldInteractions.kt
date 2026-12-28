package com.mycorrhizal.crm.domain.repository

/**
 * Issue #4316: calls and texts kept for the signed-in user but recorded for another
 * server address, so they wait until the user says whether it is the same server.
 * [oldServerUrl] is null for items kept by an app version that did not record it.
 */
data class HeldInteractions(val count: Int, val oldServerUrl: String?, val newServerUrl: String)
