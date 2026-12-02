plugins {
    id("mycorrhizal.android.library")
    id("mycorrhizal.android.hilt")
    id("org.jetbrains.kotlin.plugin.compose")
    // Issue #2534: record/verify Compose screenshot goldens on the Robolectric
    // stack (recordRoborazziDebug / verifyRoborazziDebug).
    alias(libs.plugins.roborazzi)
}

// Issue #2534: goldens are committed next to the tests, not in build/, so a
// review sees the changed pixels. A failing verify writes
// `<golden>_actual`/`<golden>_compare` under build/outputs/roborazzi/, which the
// android-unit CI job uploads on failure.
roborazzi {
    outputDir.set(file("src/test/screenshots"))
}

android {
    namespace = "com.mycorrhizal.crm.feature.settings"
}

dependencies {
    api(project(":core:data"))
    api(project(":core:network"))
    api(project(":core:domain"))
    implementation(project(":core:ui"))
    api(project(":feature:tracking"))
    // Issue #1265: the attach wizard reuses the shared per-row import review step.
    implementation(project(":feature:import"))
    api(project(":core:model"))
    // Issue #814 Phase 2: encode the TOTP enrollment otpauth:// URI as a QR
    // bitmap (pure-Java, no scanning/camera).
    implementation(libs.zxing.core)
    // Issue #1880: parse the AboutLibraries JSON the app build embeds for the
    // third-party licenses screen. Core only — no Material UI dependency.
    api(libs.aboutlibraries.core)

    implementation(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.hilt.android)
    implementation(libs.androidx.activity.compose)
    implementation(libs.hilt.lifecycle.viewmodel.compose)
    ksp(libs.hilt.android.compiler)
    implementation(libs.androidx.core.ktx)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // Issue #2534: Compose screenshot regression. The capture extensions we use
    // (SemanticsNodeInteraction.captureRoboImage + RobolectricDeviceQualifiers)
    // ship in `roborazzi` itself, so only that artifact is on the module's test
    // classpath; see :feature:contacts for the rule-free API that is not used.
    testImplementation(libs.roborazzi)
    // Issue #214: the shared Compose semantics a11y-sweep assertion helper.
    testImplementation(project(":core:testing"))
}
