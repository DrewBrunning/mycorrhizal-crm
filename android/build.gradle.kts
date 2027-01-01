import org.gradle.api.artifacts.component.ProjectComponentIdentifier

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.google.services) apply false
    alias(libs.plugins.about.libraries) apply false
    // Issue #2534: Compose screenshot regression (record/verify goldens).
    alias(libs.plugins.roborazzi) apply false
    // Issue #3505: non-gating PIT mutation testing on the bounded :core:network
    // and :core:data target sets (applied per module, not repo-wide).
    alias(libs.plugins.pitest) apply false
    // Issue #1908: root-side aggregate tasks (buildHealth), applied from
    // build-logic's classpath so AGP is visible to the analyzer.
    id("mycorrhizal.dependency-analysis")
}

// Issue #1908: dependency-analysis. Every item below is an accepted exception
// with its reason; everything else `buildHealth` reports fails the build
// (`onAny` fail), and so fails the `Android (Gradle)` CI job.
//
// - Transitive usage: the Compose BOM and the AndroidX constraints
//   deliberately supply many artifacts; declaring each one directly would
//   duplicate the BOM and add churn without changing the resolved graph.
// - The uniform unit-test toolkit is declared once by the convention plugin
//   (`configureAndroidTestCommon`, `configureJacoco`) so every module can write
//   a test without touching its build file; a module that has no test yet, or
//   uses only some of the toolkit, is not misdeclared.
// - `ui-test-manifest` is a `debugImplementation` on purpose: the manifest
//   merges into the debug APK, and the analyzer's `debugRuntimeOnly` advice
//   does not change the merged result.
dependencyAnalysis {
    issues {
        all {
            onAny {
                severity("fail")
            }
            onUsedTransitiveDependencies {
                severity("ignore")
            }
            onUnusedDependencies {
                exclude(
                    "org.jacoco:org.jacoco.agent",
                    "androidx.test.ext:junit",
                    "app.cash.turbine:turbine",
                    "junit:junit",
                    "io.mockk:mockk",
                    // Annotation processors and generated code, which the analyzer
                    // cannot see: @HiltWorker needs work-runtime (and the app's
                    // instrumented tests use its ktx builders), Room's generated DAOs
                    // need room-ktx, and the Converters adapters need moshi-kotlin.
                    "androidx.work:work-runtime-ktx",
                    "androidx.room:room-ktx",
                    "com.squareup.moshi:moshi-kotlin",
                    // Supplies coil-core (`SingletonImageLoader`), which the analyzer
                    // sees as a transitive use and so flags this unused.
                    "io.coil-kt.coil3:coil-compose",
                    // Supplies `Icons` via its icons-core dependency; the analyzer
                    // attributes the classes to icons-core and flags this unused.
                    "androidx.compose.material:material-icons-extended",
                    "org.jetbrains.kotlinx:kotlinx-coroutines-test",
                )
            }
            onIncorrectConfiguration {
                // The hilt convention plugin declares hilt-android as
                // `implementation` in every Hilt module; it is not part of any
                // module's public API.
                exclude("com.google.dagger:hilt-android")
            }
            onRuntimeOnly {
                exclude(
                    "androidx.compose.ui:ui-test-manifest",
                    "androidx.test:core",
                    "androidx.test:runner",
                    "org.robolectric:robolectric",
                )
            }
        }
    }
}

// Issue #942: Gradle dependency locking, so Trivy's license scanner
// (../.github/workflows/license-compliance.yml) has a `gradle.lockfile` per
// module to read licenses from — the same way it reads `go.sum`/`yarn.lock`
// for the other two ecosystems.
//
// Deliberately narrower than the textbook "lock every configuration" recipe
// (`dependencyLocking { lockAllConfigurations() }`): AGP publishes dozens of
// internal `isCanBeResolved` configurations per module (lint, test-fixtures
// metadata, androidTest/unit-test classpaths, the app's benchmark-only build
// type, and — for reasons that don't reproduce through a single named task
// and aren't worth chasing further here — even the plain `debug` compile
// classpath on every module) whose consumer attributes a plain
// `Configuration.resolve()` cannot fully disambiguate the way AGP's own
// variant-aware compile/link tasks do, and fail with a variant-ambiguity
// build error rather than a real dependency problem. `lockAllConfigurations()`
// would also demand a lock entry for every one of those the moment anything
// resolves them (a normal `assembleDebug`/`testDebugUnitTest`), breaking
// ordinary CI runs.
//
// None of that is what ships anyway: `debug`/test dependencies never reach a
// distributed build, and `benchmark` is "[n]ever distributed" per
// app/build.gradle.kts. Only `release` — compile and runtime, the classpath
// that actually becomes the published APK — is what the license/typosquat
// gate this issue is about needs to see, so only that pair is opted into
// locking.
// Files outside android/ that unit tests read. Declared as test inputs so a change
// to one re-runs the tests instead of restoring a cached pass. Keep in step with the
// `android` filter in .github/filters.yaml (internal/compatci/android_filter_test.go
// checks both).
val externalTestInputs = listOf(
    "backend/middleware/api_scope.go",
    "backend/models/activity.go",
    "backend/models/field_selection.go",
    "backend/models/gift.go",
    "backend/models/import.go",
    "backend/models/life_event.go",
    "backend/models/life_event_type_registry.go",
    "backend/models/relationship_type_registry.go",
    "backend/openapi.yaml",
    "backend/services/contact_merge_service.go",
    "backend/services/import_service.go",
    "frontend/src/i18n/locales",
    "shared/address-formats.json",
    "shared/csv-formula-vectors.json",
    "testdata/geo-uri-fixtures.json"
)

subprojects {
    val externalFiles = externalTestInputs.map { rootDir.resolve("../$it") }
    tasks.withType<Test>().configureEach {
        inputs.files(externalFiles)
            .withPropertyName("externalTestInputs")
            .withPathSensitivity(PathSensitivity.RELATIVE)
    }
}

subprojects {
    // `:macrobenchmark` is a `com.android.test` module that is never shipped
    // and has no `release` build type of its own to lock (see its own
    // build.gradle.kts) — nothing here applies to it.
    if (name == "macrobenchmark") {
        return@subprojects
    }

    // Suffix match, not an exact set: :app has a `distribution` flavor
    // dimension (issue #1133), so its release classpaths are
    // `obtainiumRelease*`/`fossRelease*`/`playRelease*` rather than the
    // unflavored `release*`. Each flavor gets its own lock entries — they are
    // genuinely different graphs (`foss` carries no Firebase) — while the
    // library modules keep matching the unflavored names. Both spellings end in
    // `eleaseRuntimeClasspath`/`eleaseCompileClasspath` (the build type is
    // lowercase at the start of an unflavored name and mid-camelCase, hence
    // capitalized, in a flavored one).
    fun isLockedClasspath(name: String): Boolean =
        name.endsWith("eleaseCompileClasspath") || name.endsWith("eleaseRuntimeClasspath")

    configurations.matching { isLockedClasspath(it.name) }.configureEach {
        resolutionStrategy.activateDependencyLocking()
    }

    // Forces real artifact resolution of every external (non-project)
    // dependency on the locked classpaths — the operation both
    // `verifyDependencyLocks` and `downloadLicenseScanArtifacts` need,
    // exposed as a shared, eager (non-lenient) resolution:
    //
    //  - It is what actually enforces the lock: dependency locking rejects a
    //    graph that no longer matches the committed `gradle.lockfile`
    //    ("Cannot find a version ... that satisfies the version
    //    constraints ... Dependency version enforced by Dependency
    //    Locking"), but only when something forces *eager* resolution.
    //    `incoming.resolutionResult` alone is lazy/lenient — it hands back
    //    the graph as data, `FAILED` nodes included, without ever throwing —
    //    so a task that only touches `resolutionResult` silently reports
    //    success even when a manifest change has drifted from the lock. A
    //    real artifact fetch does throw.
    //  - Excluding project components from the `ArtifactView` (rather than
    //    passing `lenient(true)`, which would also swallow the real lock
    //    failure above) is what avoids the secondary-variant ambiguity
    //    described below — local modules were never a license or
    //    lock-drift question in the first place.
    //
    // Plain `Configuration.resolve()` would hit that ambiguity: AGP's
    // project-to-project configurations (`releaseApiElements`/
    // `releaseRuntimeElements`) publish several secondary variants
    // (android-manifest, r-class-jar, jar, android-lint, …) distinguished
    // only by the `artifactType` attribute that a generic resolve doesn't
    // specify — AGP's own compile/link tasks request a specific one via
    // their own ArtifactView, but a bare `.resolve()` here cannot, and fails
    // with a variant-ambiguity error against every local module dependency,
    // not a real dependency problem.
    fun resolveExternalArtifacts() {
        configurations
            .filter { it.isCanBeResolved && isLockedClasspath(it.name) }
            .forEach { config ->
                config.incoming.artifactView {
                    componentFilter { id -> id !is ProjectComponentIdentifier }
                }.files.files
            }
    }

    tasks.register("resolveAndLockAll") {
        notCompatibleWithConfigurationCache("Filters configurations at execution time")
        doFirst {
            require(gradle.startParameter.isWriteDependencyLocks) {
                "resolveAndLockAll must be run as `./gradlew resolveAndLockAll --write-locks`"
            }
        }
        doLast { resolveExternalArtifacts() }
    }

    // The verify-lockfile CI step (issue #942's fix): the same eager
    // resolution as above, without `--write-locks`, so a manifest change
    // that has drifted from the committed lock fails the build instead of
    // silently regenerating it.
    tasks.register("verifyDependencyLocks") {
        notCompatibleWithConfigurationCache("Filters configurations at execution time")
        doLast { resolveExternalArtifacts() }
    }

    // license-compliance.yml's Gradle job companion to `go mod download` /
    // `yarn install`: Trivy's license scanner reads LICENSE metadata out of
    // the actual downloaded artifact files, not the lockfile's coordinates
    // alone, so those files must exist in the local Gradle module cache
    // before Trivy runs.
    tasks.register("downloadLicenseScanArtifacts") {
        notCompatibleWithConfigurationCache("Filters configurations at execution time")
        doLast { resolveExternalArtifacts() }
    }
}
