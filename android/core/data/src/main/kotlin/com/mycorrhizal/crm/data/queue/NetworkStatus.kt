package com.mycorrhizal.crm.data.queue

import android.content.Context
import android.net.ConnectivityManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Whether the device has a network at all; it says nothing about reaching the server. */
fun interface NetworkStatus {
    fun hasNetwork(): Boolean
}

class AndroidNetworkStatus @Inject constructor(
    @ApplicationContext private val context: Context
) : NetworkStatus {
    override fun hasNetwork(): Boolean =
        context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
}
