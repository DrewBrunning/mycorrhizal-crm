plugins {
    id("mycorrhizal.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
    // Issue #3112: per-theme gallery goldens on the Robolectric stack
    // (recordRoborazziDebug / verifyRoborazziDebug), as in :feature:settings.
    alias(libs.plugins.roborazzi)
}

// Issue #3112: goldens are committed next to the tests, not in build/, so a
// review sees the changed pixels. A failing verify writes
// `<golden>_actual`/`<golden>_compare` under build/outputs/roborazzi/, which the
// android-unit CI job uploads on failure.
roborazzi {
    outputDir.set(file("src/test/screenshots"))
}

android {
    namespace = "com.mycorrhizal.crm.ui"
}

dependencies {
    api(project(":core:model"))
    api(project(":core:domain"))
    api(project(":core:network"))

    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.ui.graphics)
    api(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    api(libs.androidx.compose.foundation)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // Issue #3112: ThemeGalleryScreenshotTest (captureRoboImage +
    // RobolectricDeviceQualifiers ship in `roborazzi` itself).
    testImplementation(libs.roborazzi)
}

// NoRawErrorMessageTest reads the feature modules' sources; declare them so a
// change there re-runs the test instead of reusing a cached pass.
tasks.withType<Test>().configureEach {
    inputs.files(fileTree("../../feature") { include("*/src/main/**/*.kt") })
        .withPropertyName("featureSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // TimePatternGuardTest also reads the app's and the shared modules' sources.
    inputs.files(fileTree("../..") { include("app/src/main/**/*.kt", "core/*/src/main/**/*.kt") })
        .withPropertyName("appAndCoreSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // ServerContactFieldLabelsTest reads the server's field tables.
    inputs.files(
        "../../backend/services/contact_merge_service.go",
        "../../backend/services/import_service.go"
    ).withPropertyName("serverFieldTables")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
