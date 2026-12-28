plugins {
    id("mycorrhizal.android.library")
}

android {
    namespace = "com.mycorrhizal.crm.domain"
}

dependencies {
    api(project(":core:model"))
    // UnsentRepository reports failures as ApiError (ADR 0052).
    api(project(":core:network"))
    api(libs.kotlinx.coroutines.core)
    compileOnly(libs.javax.inject)
}

// Issue #3714: ServerFeatureEndpointFloorTest scans ApiClient.kt's source for the endpoints the
// app calls. The file is a declared input, so editing ApiClient re-runs the guard instead of
// reusing a cached pass. `-PapiClientSource=<file>` points it at another copy (used once to
// derive the v1.8.0 baseline from `git show v1.8.0:...`).
tasks.withType<Test>().configureEach {
    val apiClient = providers.gradleProperty("apiClientSource").orElse(
        layout.projectDirectory
            .file("../network/src/main/kotlin/com/mycorrhizal/crm/network/ApiClient.kt")
            .asFile.absolutePath
    )
    inputs.file(apiClient).withPropertyName("apiClientSource")
    systemProperty("apiClient.source", apiClient.get())
}
