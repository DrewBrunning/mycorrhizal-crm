plugins {
    id("mycorrhizal.android.library")
    id("com.google.devtools.ksp")
    id("pl.droidsonroids.pitest")
}

android {
    namespace = "com.mycorrhizal.crm.network"

    // Issues #257 + #266: the contract fixtures at /testdata/contract-fixtures
    // (repo root) are the single canonical copy web's vitest suite reads via a
    // TS `import`; this adds them to :core:network's test classpath directly
    // rather than duplicating the files into src/test/resources. The files are
    // GENERATED from backend/openapi.yaml's response examples by
    // `go run ./cmd/gencontract` — never hand-edited.
    sourceSets {
        getByName("test") {
            resources.directories += "../../../testdata/contract-fixtures"
        }
    }
}

dependencies {
    api(project(":core:model"))
    api(libs.okhttp)
    implementation(libs.okhttp.logging)
    api(libs.moshi)
    testImplementation(libs.moshi.kotlin)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Issue #3505: non-gating mutation testing. A bounded, behaviour-heavy target
// set (the interceptor/filename-parse logic the network tests pin) keeps the
// nightly leg short; the full module is not mutated. Thresholds stay at 0 so
// a survivor is reported, never a PR or nightly gate — the score is compared
// over time in android/AGENTS.md before deciding whether to ratchet/gate.
pitest {
    targetClasses.set(
        setOf(
            "com.mycorrhizal.crm.network.RetryInterceptor",
            "com.mycorrhizal.crm.network.ClientVersionInterceptor",
            "com.mycorrhizal.crm.network.BaseUrlInterceptor",
            "com.mycorrhizal.crm.network.ContentDisposition",
        ),
    )
    targetTests.set(
        setOf(
            "com.mycorrhizal.crm.network.RetryInterceptorTest",
            "com.mycorrhizal.crm.network.ClientVersionInterceptorTest",
            "com.mycorrhizal.crm.network.BaseUrlInterceptorTest",
            "com.mycorrhizal.crm.network.ContentDispositionTest",
        ),
    )
    threads.set(2)
    outputFormats.set(setOf("HTML", "XML"))
    timestampedReports.set(false)
    exportLineCoverage.set(true)
    mutationThreshold.set(0)
    coverageThreshold.set(0)
    failWhenNoMutations.set(true)
    // The tests are JUnit 4, so PIT needs no JUnit Platform launcher. Leaving
    // the default on makes the plugin resolve a detached configuration while
    // AGP's dependency-analysis task is being created, which Gradle 9 rejects
    // ("resolution ... without an exclusive lock").
    addJUnitPlatformLauncher.set(false)
}
