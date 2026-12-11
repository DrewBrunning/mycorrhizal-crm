package com.mycorrhizal.crm.di

import com.mycorrhizal.crm.feature.tracking.FcmAvailability
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Reaches the flavor-bound push seam from the instrumented E2E suite
 * (`NotificationDeviceLifecycleTest`, issue #3472) so the nightly `foss` leg can
 * assert the real `FossPushModule` binding reports push unavailable and
 * registration degrades to a no-op.
 *
 * It must live in the app's own sources, not in androidTest: Hilt aggregates
 * `@EntryPoint` interfaces into the component generated for
 * `MycorrhizalApplication` at app compile time, so one declared in the test APK
 * is never part of that component and `EntryPointAccessors.fromApplication`
 * fails with a ClassCastException (same reason as
 * [LocalServerHostEntryPoint]).
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface PushSeamEntryPoint {
    fun fcmAvailability(): FcmAvailability
}
