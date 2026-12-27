plugins {
    id("mycorrhizal.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.mycorrhizal.crm.testing"

    // Issue #4189: MockApiServer serves the spec-generated contract fixtures
    // from their one canonical directory, as :core:network's tests do.
    sourceSets {
        getByName("main") {
            resources.directories += "../../../testdata/contract-fixtures"
        }
    }
}

// Issue #214: this module's *main* source set (not `test`) holds shared test
// support code — the Compose semantics-tree a11y assertion helper — so any
// feature module's `test` source set can reach it via
// `testImplementation(project(":core:testing"))`. Kotlin/Gradle don't share
// `test` source sets across modules, so putting it in `main` (the
// Now-In-Android `core:testing` pattern) is the standard way around that.
dependencies {
    api(project(":core:data"))
    implementation(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.ui.test.junit4)
    // Issue #1483: AssumeOrFailInCi uses JUnit's Assume and reads the instrumentation arguments.
    implementation(libs.junit)
    implementation(libs.androidx.test.runner)
    // Issue #4189: MockApiServer. This module is only ever a test dependency.
    implementation(libs.mockwebserver)
    // `createComposeRule()` needs the ComponentActivity from the test manifest,
    // and this module's own `test` source set now exercises the sweep helper
    // with real clickable/toggleable composables.
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.foundation)
    testImplementation(libs.androidx.compose.material3)
    testImplementation(project(":core:network"))
}
