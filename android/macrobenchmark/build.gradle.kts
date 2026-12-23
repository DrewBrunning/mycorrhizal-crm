/**
 * Issue #263: `:macrobenchmark` — an `androidx.benchmark.macro` module measuring
 * app cold/warm/hot startup ([StartupBenchmark]) and dashboard render/scroll
 * frame timing ([DashboardRenderBenchmark]).
 *
 * This is deliberately a bare `com.android.test` module: it does NOT apply the
 * `mycorrhizal.android.*` convention plugins (no detekt / JaCoCo / Robolectric
 * stack — none of which make sense for an on-device benchmark), and it does NOT
 * apply the `androidx.benchmark` Gradle plugin (only the runtime library), so
 * there is no AGP-version compatibility gate to keep in sync.
 *
 * Run it (needs an emulator/device — see README-developer.md → "Android
 * macrobenchmark"):
 *
 *   cd android && ./gradlew :macrobenchmark:connectedCheck
 *
 * (The `suppressErrors` list that lets this run on an emulator is baked into
 * `defaultConfig.testInstrumentationRunnerArguments` below — no `-P` flag
 * needed.)
 *
 * The dashboard scenario additionally needs the `docker-compose.test.yml`
 * backend reachable (same one the instrumented E2E suite uses); pass its origin
 * with `-Pandroid.testInstrumentationRunnerArguments.serverUrl=http://…:7300`.
 * Results (benchmarkData.json + Perfetto traces) land under
 * `macrobenchmark/build/outputs/` and are uploaded as a CI artifact; CI never
 * gates on the absolute numbers (emulator variance) — it is a trend signal.
 */
plugins {
    // No version: the Android Gradle Plugin (which carries `com.android.test`)
    // is already on the build classpath via the `build-logic` included build,
    // exactly as the `mycorrhizal.android.*` convention plugins apply
    // `com.android.application` unversioned. AGP 9's built-in Kotlin compiles
    // this module's Kotlin sources; no separate kotlin-android plugin (and no
    // explicit jvmTarget — it defaults to compileOptions.targetCompatibility).
    id("com.android.test")
    // Issue #1908: dependency advice also covers this (non-shipped) module.
    id("mycorrhizal.dependency-analysis")
}

android {
    namespace = "com.mycorrhizal.crm.macrobenchmark"
    // Matches the app / convention-plugin AndroidConfig.COMPILE_SDK and
    // COMPILE_SDK_MINOR.
    compileSdk = 37
    compileSdkMinor = 1

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        // Macrobenchmark requires API 23+; the CI emulator (android-tests.yml)
        // is API 35. Aligned with the app's minSdk 26.
        minSdk = 26
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Issue #1133: :app has a `distribution` flavor dimension
        // (obtainium/play/foss). This test module is not flavored, so it must
        // pick one explicitly — the gold-standard `obtainium` build, which is
        // what local/CI macrobenchmarking has always measured.
        missingDimensionStrategy("distribution", "obtainium")

        // androidx.benchmark reads `suppressErrors` as an *instrumentation
        // runner argument*, not a Gradle property — passing it as
        // `-Pandroidx.benchmark.suppressErrors=…` (missing the
        // `android.testInstrumentationRunnerArguments.` namespace) is silently
        // ignored, and the run aborts with `ERRORS (not suppressed): EMULATOR`.
        // Bake it in here (the form the library's own error message
        // prescribes): the CI emulator and a local emulator are both valid for
        // the *relative* trend this non-gating job tracks, even though neither
        // is a valid absolute-perf device.
        testInstrumentationRunnerArguments["androidx.benchmark.suppressErrors"] =
            "EMULATOR,UNLOCKED,LOW-BATTERY,ACTIVITY-MISSING"
    }

    // `com.android.test` modules default to a single `debug` build type. The
    // benchmark must run against the app's `benchmark` variant (release-shaped,
    // profileable — see app/build.gradle.kts), so mirror it here; the app-side
    // `matchingFallbacks` covers any library dependency that only has `release`.
    buildTypes {
        create("benchmark") {
            initWith(getByName("debug"))
            matchingFallbacks += listOf("release")
        }
    }

    targetProjectPath = ":app"
    // The test APK self-instruments (no separate instrumentation target app).
    experimentalProperties["android.experimental.self-instrumenting"] = true
}

// Only the `benchmark` variant is meaningful; disable the rest so
// `connectedCheck` doesn't try to run an empty `debug` connected suite.
androidComponents {
    beforeVariants(selector().all()) {
        it.enable = it.buildType == "benchmark"
    }
}

dependencies {
    implementation(libs.junit)
    implementation(libs.androidx.test.ext.junit)
    runtimeOnly(libs.androidx.test.runner)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
}
