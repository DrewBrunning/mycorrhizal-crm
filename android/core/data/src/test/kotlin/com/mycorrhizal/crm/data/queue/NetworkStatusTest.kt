package com.mycorrhizal.crm.data.queue

import android.content.Context
import android.net.ConnectivityManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NetworkStatusTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `no active network means offline`() {
        val status = AndroidNetworkStatus(context)
        assertTrue(status.hasNetwork())

        shadowOf(context.getSystemService(ConnectivityManager::class.java))
            .setDefaultNetworkActive(false)
        shadowOf(context.getSystemService(ConnectivityManager::class.java))
            .setActiveNetworkInfo(null)

        assertFalse(status.hasNetwork())
    }
}
