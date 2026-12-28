package com.mycorrhizal.crm.e2e

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry

/** Runs [command] as the shell user and returns its output. */
internal fun shell(command: String): ByteArray = ParcelFileDescriptor.AutoCloseInputStream(
    InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
).use { it.readBytes() }

/**
 * Turns wifi and mobile data off or on and waits until the app can see the change. Does nothing
 * below Android 10: `svc wifi disable` crashes on the API 26 emulator image CI's minimum-SDK leg
 * runs, so there the unreachable [FaultProxy] alone stands for "offline".
 */
internal fun setDeviceNetwork(enabled: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
    val verb = if (enabled) "enable" else "disable"
    shell("svc wifi $verb")
    shell("svc data $verb")
    val connectivity = InstrumentationRegistry.getInstrumentation().targetContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val deadline = System.currentTimeMillis() + NETWORK_TIMEOUT_MS
    while ((connectivity.activeNetwork != null) != enabled) {
        check(System.currentTimeMillis() < deadline) { "the device network did not $verb" }
        Thread.sleep(POLL_MS)
    }
    if (!enabled) return
    // Data tends to come back first; wait for wifi so the default network does not move again
    // under a connection. A device without wifi just waits out the settle time.
    val settled = System.currentTimeMillis() + WIFI_SETTLE_MS
    while (System.currentTimeMillis() < settled) {
        val wifi = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        if (wifi) return
        Thread.sleep(POLL_MS)
    }
}

private const val NETWORK_TIMEOUT_MS = 60_000L
private const val POLL_MS = 200L
private const val WIFI_SETTLE_MS = 20_000L
