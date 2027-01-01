package com.mycorrhizal.crm.buildlogic

import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.Lint
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType
import org.gradle.kotlin.dsl.getByType
import org.gradle.testing.jacoco.plugins.JacocoPluginExtension
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.gradle.api.file.FileVisitor
import org.gradle.api.file.FileVisitDetails
import org.gradle.api.artifacts.ProjectDependency
import org.jacoco.core.instr.Instrumenter
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask
import org.jacoco.core.runtime.OfflineInstrumentationAccessGenerator
import java.io.File
import org.gradle.testretry.TestRetryTaskExtension
import org.gradle.api.artifacts.VersionCatalogsExtension

/**
 * Shared Android configuration for both library and application modules:
 * compileSdk/minSdk, JVM target, and the common test stack
 * (JUnit 4 + Robolectric + MockK + Turbine + kotlinx-coroutines-test).
 *
 * AGP 9 note: `CommonExtension` is non-generic and exposes only getters for the
 * DSL objects (`defaultConfig`, `compileOptions`, `testOptions`); the `{}` block
 * forms live on the concrete `Application`/`Library` extensions. This shared
 * function mutates through the getter objects so it works on either.
 */
internal object AndroidConfig {
    // Bumped 35 -> 37 alongside the composeBom update: 2026.08.00's
    // compose-ui/foundation/runtime artifacts require compileSdk 37+.
    // Robolectric unit tests are unaffected -- they pin their own simulated
    // SDK independently (configureAndroidTestCommon's enabledSdks below, and
    // each test class's own `@Config(sdk = [35])`), so this only changes what
    // platform APIs the real app compiles/targets against, not what SDK the
    // test JVM emulates.
    const val COMPILE_SDK = 37
    // Coil 3.7.0 (bumped in #4001) requires compileSdk 37.1+; its AAR
    // metadata fails the build when the app compiles against 37.0.
    const val COMPILE_SDK_MINOR = 1

    // COMPAT-01 (issue #472): 26 (Android 8.0 Oreo) because
    // MycorrhizalApplication/MycorrhizalApp create NotificationChannels, an
    // API-26 concept the app's notification features (push, ntfy, Gotify)
    // depend on with no lower-API fallback path. Raising this drops real
    // devices still on Android 8-9 and is a breaking change under
    // docs/breaking-change-policy.md (MAINT-02, issue #491) -- it needs that
    // process, not an incidental bump. Full rationale, and every other
    // supported-version floor: docs/development/supported-runtime-matrix.md.
    const val MIN_SDK = 26
    const val TARGET_SDK = 37
}

/**
 * Applies the Android/JVM/test baseline to any android module.
 *
 * [checkDependencies] is only enabled for the application module: with
 * `checkDependencies = true` lint analyses a module's library dependencies
 * from that module's variant, so setting it on every library would lint the
 * same sources once per consumer (issue #1902).
 */
internal fun Project.configureAndroidCommon(
    extension: CommonExtension,
    checkDependencies: Boolean = false,
) {
    extension.apply {
        compileSdk = AndroidConfig.COMPILE_SDK
        compileSdkMinor = AndroidConfig.COMPILE_SDK_MINOR
        defaultConfig.minSdk = AndroidConfig.MIN_SDK
        // Bytecode stays at 17 although CI builds on JDK 25: F-Droid's build
        // server compiles the FOSS flavor with its own (Debian) JDK, 17 today,
        // and a higher target would fail there. Kotlin output gains nothing
        // from 21. Raise it only together with the F-Droid recipe's JDK.
        compileOptions.sourceCompatibility = JavaVersion.VERSION_17
        compileOptions.targetCompatibility = JavaVersion.VERSION_17
        testOptions.unitTests.isIncludeAndroidResources = true
    }

    configureLint(extension.lint, checkDependencies)
    configureLintSourceOrdering()
    configureKotlinWarnings()
    configureAndroidTestCommon()
    configureJacoco()
    configureDetekt()
}

/**
 * v1.5.0 review: a Kotlin compiler warning fails the build. Before this, a
 * deprecation or unchecked-cast warning only scrolled past in the log, and on
 * CI most compile tasks are restored FROM-CACHE, so the warning was not even
 * printed. `-Pmycorrhizal.allowKotlinWarnings=true` relaxes it for a local
 * experiment; CI never sets it.
 */
internal fun Project.configureKotlinWarnings() {
    val allowWarnings = providers.gradleProperty("mycorrhizal.allowKotlinWarnings")
        .map { it.toBoolean() }
        .orElse(false)
    tasks.withType<KotlinCompilationTask<*>>().configureEach {
        compilerOptions.allWarningsAsErrors.set(allowWarnings.map { !it })
        // Moshi codegen (KSP, 1.15.x) emits `.toInt()` on an Int in generated
        // adapters such as CardJsonAdapter. Generated code can't be edited or
        // @Suppress-ed, so this one diagnostic is disabled. The cost is that a
        // redundant conversion in hand-written code no longer warns either;
        // revisit when a Moshi release stops emitting it.
        compilerOptions.freeCompilerArgs.add("-Xwarning-level=REDUNDANT_CALL_OF_CONVERSION_METHOD:disabled")
        // Unit tests drive coroutines with kotlinx-coroutines-test's
        // experimental API (advanceUntilIdle, UnconfinedTestDispatcher, ...);
        // opt them all in here rather than annotating every test class.
        if (name.contains("UnitTest")) {
            compilerOptions.optIn.add("kotlinx.coroutines.ExperimentalCoroutinesApi")
        }
    }
}

/**
 * Issue #358: detekt is the Kotlin correctness/smell analyzer complementing
 * CodeQL (taint) + mobsfscan (manifest/intent/secret) for the Android app.
 * Applied to every module so `./gradlew detekt` at the root covers them all,
 * the same way `configureAndroidTestCommon`/`configureJacoco` are shared.
 *
 * `buildUponDefaultConfig` keeps the curated default rule set and layers only
 * this repo's tweaks from config/detekt/detekt.yml on top.
 */
internal fun Project.configureDetekt() {
    pluginManager.apply("dev.detekt")
    extensions.configure<dev.detekt.gradle.extensions.DetektExtension>("detekt") {
        config.setFrom(rootProject.file("config/detekt/detekt.yml"))
        buildUponDefaultConfig.set(true)
        parallel.set(true)
    }
    // Issue #1901: ktlint's rules ship as detekt's own wrapper rule set, so the
    // formatting gate is the same `detekt` task with one config and one report
    // (no standalone ktlint/Spotless analyzer). Version tracked with `detekt`.
    dependencies {
        "detektPlugins"(libs("detekt-rules-ktlint-wrapper"))
        // Issue #1908: Compose correctness rules (modifier placement/root,
        // remember-less state, unstable params, ViewModel forwarding, ...),
        // which neither detekt's defaults nor Android Lint understand. The
        // 0.6.10 artifact is built against detekt 2.0.0-alpha.7 (the pinned
        // version), so it shares this task/config/report and adds no CI step.
        "detektPlugins"(libs("compose-rules-detekt"))
    }
    // detekt's embedded Kotlin compiler derives its JVM target from the build
    // JVM, which on JDK 25 would default to target 25. The Android modules
    // compile to 17 (see configureAndroidCommon); pin detekt to the same value
    // so it analyses the same bytecode target. detekt 2.0 no longer rejects a
    // JDK 25 build JVM, so this is a consistency pin, not a compatibility workaround.
    tasks.withType<dev.detekt.gradle.Detekt>().configureEach {
        jvmTarget.set("17")
    }
    // The base `detekt` task's default source is src/main + src/test only.
    // Formatting applies to every hand-written Kotlin file, including the
    // androidTest suite and the distribution/flavor source sets, so widen the
    // gate's scope. (The variant-aware `detektDebug`/`detektMain` tasks keep
    // their compilation-scoped inputs.)
    tasks.withType<dev.detekt.gradle.Detekt>().matching { it.name == "detekt" }.configureEach {
        setSource(fileTree("src") { include("**/*.kt") })
    }
}

/**
 * Issue #1902: lint warnings fail the build, the same way Kotlin compiler
 * warnings do since #1900. Before this only lint *errors* failed, so
 * `UnusedResources`, `MissingTranslation`, `Range`, ... scrolled past in a
 * report nobody opened. `android/lint.xml` (shared by every module through
 * `lintConfig`) carries the deliberate exceptions, each with a reason; there
 * is no `lint-baseline.xml`.
 *
 * [checkDependencies] is true for `:app` only. The application variant is the
 * one whose dependency graph is the shipped app, so linting dependencies from
 * there covers them once; enabling it on every library would repeat the work.
 *
 * Issue #214: every check in Android Lint's built-in `Accessibility` category
 * is pinned to `error` so a regression fails `lintDebug`, not just warns.
 * `abortOnError` is left at AGP's default (`true`).
 *
 * This is the full category list, not a hand-picked subset — verified via
 * `lint --show` against lint-checks 32.3.1 (the version bundled with this
 * project's AGP 9.5.1):
 *   - `ContentDescription` — ImageView/ImageButton without a description.
 *   - `LabelFor` — EditText without an associated label.
 *   - `KeyboardInaccessibleWidget` — clickable but not focusable.
 *   - `ClickableViewAccessibility` — a custom onTouchEvent/OnTouchListener
 *     with no matching `performClick`.
 *   - `GetContentDescriptionOverride` — overriding `getContentDescription()`
 *     instead of calling `setContentDescription()`.
 *
 * All five target View/XML layouts. This app is 100% Jetpack Compose and has
 * zero XML layouts today, so this pin is defense-in-depth for any future XML
 * use (a notification layout, a widget, ...), not today's real coverage.
 * Compose's actual a11y surface is the semantics tree, which lint only
 * partially reaches — no bundled lint check (this project's core lint-checks
 * jar, nor the androidx.compose.ui/material/material3/foundation lint jars
 * on the classpath) currently covers touch-target size or Compose semantics
 * misuse. That's what `core:testing`'s `assertAccessibleSemantics` sweep
 * (mounted per top-level screen in each feature module's tests) is for.
 */
internal fun Project.configureLint(lint: Lint, checkDependencies: Boolean) {
    lint.lintConfig = rootProject.file("lint.xml")
    lint.warningsAsErrors = true
    lint.checkDependencies = checkDependencies
    lint.error += setOf(
        "ContentDescription",
        "LabelFor",
        "KeyboardInaccessibleWidget",
        "ClickableViewAccessibility",
        "GetContentDescriptionOverride",
    )
}

private val TEST_LINT_ANALYSIS_TASK = Regex("lintAnalyze.*(UnitTest|AndroidTest)")
private val JAVA_GENERATING_TASK =
    Regex("ksp.*Kotlin|hiltJavaCompile.*|hiltAggregateDeps.*|generate.*BuildConfig|compile.*JavaWithJavac")

/**
 * Issue #4285: a test-source lint analysis gets a lint model with an empty main
 * source set (`<sourceProviders>`), so lint indexes the whole module directory
 * as a Java source root, including every variant's generated `.java` files
 * under `build/`. KSP or Hilt rewriting those files during the analysis crashes
 * it with "Unexpected failure during lint analysis" (a FIR resolve error). The
 * analyses therefore run after the module's Java-generating tasks when both are
 * in the task graph. `mustRunAfter` only orders; it adds no task to a build.
 */
internal fun Project.configureLintSourceOrdering() {
    val generators = tasks.named { JAVA_GENERATING_TASK.matches(it) }
    tasks.named { TEST_LINT_ANALYSIS_TASK.matches(it) }.configureEach {
        mustRunAfter(generators)
    }
}

internal fun Project.configureAndroidTestCommon() {
    dependencies {
        "testImplementation"(libs("junit"))
        "testImplementation"(libs("robolectric"))
        "testImplementation"(libs("androidx.test.core"))
        "testImplementation"(libs("androidx.test.ext.junit"))
        "testImplementation"(libs("mockk"))
        "testImplementation"(libs("turbine"))
        "testImplementation"(libs("kotlinx.coroutines.test"))
    }
    // Issue #268: retry failed tests once on CI so a flaky test doesn't fail
    // the required check. `failOnPassedAfterRetry` stays false (the plugin
    // default): a test that fails once then passes on retry keeps the task
    // green, and the flake is surfaced by the CI "Detect flaky unit tests"
    // step (Gradle retains the failed attempt in the test-results XML even
    // when the retry passed). Off locally (no CI env var) so dev iteration
    // isn't slowed by re-runs.
    //
    // Issue #974: retrying every failure with no non-retried run meant a
    // flaky test never produced a hard failure. GITHUB_EVENT_NAME is a
    // default Actions env var; on the nightly `schedule` run (android-tests
    // .yml's "Android (Gradle)" job, which now runs unconditionally on
    // schedule) maxRetries is 0, so the task fails on the first failure
    // instead of retrying it away. PR/push keep the single retry.
    pluginManager.apply("org.gradle.test-retry")
    val isCi = providers.environmentVariable("CI").isPresent
    val isNightlySchedule = providers.environmentVariable("GITHUB_EVENT_NAME").orNull == "schedule"
    tasks.withType<Test>().configureEach {
        // mockk (ByteBuddy) attaches its agent at runtime. JDK 21+ prints a
        // "Java agent has been loaded dynamically" warning on every test JVM
        // and a future JDK will refuse it outright (JEP 451); opting in
        // explicitly keeps the unit tests working and the log clean on the
        // JDK 25 CI runner.
        jvmArgs("-XX:+EnableDynamicAgentLoading")
        extensions.configure<TestRetryTaskExtension> {
            if (isCi) {
                maxRetries.set(if (isNightlySchedule) 0 else 1)
                maxFailures.set(20)
            }
        }
        testLogging {
            events("passed", "failed", "skipped")
            exceptionFormat = TestExceptionFormat.FULL
        }
        // Keep date-, timezone- and locale-sensitive unit tests deterministic
        // across developer machines and CI runners. Tests that exercise another
        // zone/locale still override and restore these explicitly.
        systemProperty("user.timezone", "UTC")
        systemProperty("user.language", "en")
        systemProperty("user.country", "US")
        // Robolectric needs the Android resources to resolve themes/drawables.
        systemProperty("robolectric.enabledSdks", "35")
        // Issues #2854/#2886: Robolectric fetches its android-all jar itself,
        // outside Gradle's dependency resolution, so the repository lists in
        // settings.gradle.kts cannot redirect it -- and that unthrottled
        // fetch is exactly the shared-runner traffic Sonatype answers with
        // HTTP 429 (a ~130 MB download per CI run). Point it at the same
        // Maven Central mirror the Gradle resolution uses. The jar is pinned
        // by enabledSdks above. The mirror syncs Maven Central a few times a
        // day, so a brand-new Robolectric SDK jar can lag it by hours; if
        // that ever fails a build, wait for the sync rather than pointing
        // this back at repo1.maven.org.
        systemProperty(
            "robolectric.dependency.repo.url",
            "https://maven-central.storage-download.googleapis.com/maven2/",
        )
    }
}

// 0.8.14 is the first JaCoCo release with official Java 25 support (the
// JVM the build and tests run on); keep in sync with build-logic's
// org.jacoco.core dependency.
private const val JACOCO_TOOL_VERSION = "0.8.14"

/**
 * Issue #1133: coverage is collected from exactly one build of a module — the
 * `obtainium` flavor where a module has the `distribution` dimension (`:app`),
 * otherwise the plain `debug` build type. The other flavors exist to be built
 * and tested, not to be measured a second and third time; folding their
 * variant-mangled classes into one JaCoCo report would double-count by class
 * name. (Kotlin renames `internal` members per variant module name, e.g.
 * `performEnroll$app_obtainiumDebug`, so only a variant's own instrumented
 * class tree is a valid classpath entry for its tests.)
 */
private val COVERAGE_VARIANTS = listOf("obtainiumDebug", "debug")
private val COVERAGE_VARIANT_GLOBS = COVERAGE_VARIANTS.map { "**/$it/**" }.toTypedArray()
private val COVERAGE_EXEC_GLOBS = arrayOf(
    "jacoco/testObtainiumDebugUnitTest.exec",
    "jacoco/testDebugUnitTest.exec",
)
private val COVERAGE_UNIT_TEST_TASKS = setOf(
    "testObtainiumDebugUnitTest",
    "testDebugUnitTest",
)

// Issue #251: visibility only, no threshold/gate — a separate ticket tracks
// enforcing coverage. Applied to every module (app + library) via
// configureAndroidCommon so `./gradlew jacocoTestReport` at the root reports
// on all of them, the same way bare `./gradlew testDebugUnitTest` already
// does today.
private val JACOCO_EXCLUDES = listOf(
    // AGP/resource-generated.
    "**/R.class",
    "**/R\$*.class",
    "**/BuildConfig.*",
    "**/Manifest*.*",
    // Hilt/Dagger-generated.
    "**/Hilt_*.class",
    "**/*_Hilt*.class",
    "**/*_Factory.class",
    "**/*_MembersInjector.class",
    "**/dagger/hilt/**",
    "**/hilt_aggregated_deps/**",
    // Moshi-generated.
    "**/*JsonAdapter.class",
    // Compose compiler-synthesized holders — not code anyone writes or reviews.
    "**/ComposableSingletons\$*.class",
    "**/*ComposableSingletons*.class",
    // Room-generated (KSP) DAO/database implementations — like the Hilt/Moshi
    // entries above, generated code nobody hand-writes or reviews, so it's out
    // of scope regardless of whether a test happens to exercise it.
    "**/*_Impl.class",
    "**/*_Impl\$*.class",
    // Hand-written Hilt DI wiring (Codecov threshold review, 2026-09-04): every
    // `*Module` class in this codebase is a `@Module`/`@InstallIn` object of
    // one-line `@Provides`/`@Binds` delegations (verified: `grep -rl '^@Module'
    // android --include=*.kt` matches exactly the 4 files this pattern covers,
    // no false positives). A unit test here just re-executes the delegation —
    // it has no branch and no failure mode beyond a typo the compiler already
    // catches, so it's the same "wiring nobody meaningfully tests" category as
    // the Hilt-generated entries above, just hand-written instead of codegen'd.
    "**/*Module.class",
    // Activity/Application framework-lifecycle glue, not the pure logic in the
    // same source files. This is a single-Activity app: MainActivity's real
    // logic (deep-link/OIDC-return parsing) is deliberately factored into
    // top-level functions specifically so it's unit-testable without an
    // Activity (see MainActivity.kt's doc comments) — those compile to a
    // separate `MainActivityKt` class and stay covered. What's excluded here
    // is only the `MainActivity`/`MycorrhizalApplication` class bodies
    // themselves: `onCreate()` callback wiring that requires a live
    // Activity/Application context (splash screen, window flags, edge-to-edge
    // insets, WorkManager/Hilt worker-factory setup) and whose only failure
    // mode is "wrong call order," which the instrumented E2E suite (issue
    // #238) already exercises end-to-end.
    "**/MainActivity.class",
    "**/MycorrhizalApplication.class",
)

/**
 * Wires a `jacocoTestReport` task (XML + HTML) off `testDebugUnitTest`'s
 * execution data in every android module.
 *
 * Robolectric's sandboxed classloader loads classes separately from the one
 * JaCoco's on-the-fly agent instruments, so any code exercised only through
 * `RobolectricTestRunner` (every Compose screen, every Room-backed repository)
 * reports 0% despite passing tests. We instrument the compiled classes
 * *offline* (JaCoco `Instrumenter` + `OfflineInstrumentationAccessGenerator`)
 * and prepend the instrumented classes to the unit-test classpath, so
 * Robolectric's sandbox loads the already-instrumented bytes. The on-the-fly
 * agent is disabled and the offline runtime (`org.jacoco.agent:runtime`)
 * records to the same exec file the report already reads.
 */
internal fun Project.configureJacoco() {
    pluginManager.apply("jacoco")

    extensions.configure<JacocoPluginExtension> {
        toolVersion = JACOCO_TOOL_VERSION
    }

    val instrumentedDir = layout.buildDirectory.dir("jacoco/instrumented")
    val instrumentTask = tasks.register("jacocoInstrumentDebug") {
        group = "verification"
        description = "Offline-instruments the coverage variant's classes for Robolectric coverage."
        // The `obtainiumDebug` variant for a flavored module (:app, issue
        // #1133) and the plain `debug` for the unflavored libraries — the two
        // variants coverage is collected from, so the F-Droid/Play variants
        // don't pay for offline instrumentation. Each variant is written to
        // its own subtree (`instrumented/<variant>/…`, see below): Kotlin
        // mangles `internal` members with the variant-specific module name
        // (`performEnroll$app_fossDebug`), so the flavor trees are NOT
        // interchangeable and must not be flattened together.
        // Issue #3171: one tree per coverage variant, rooted at that
        // variant's own compiler output. Gradle tracks a fileTree's producers
        // by its root, so the old shared `intermediates/javac` and
        // `intermediates/built_in_kotlinc` roots made every variant's compile
        // (release included) an undeclared input, which failed validation
        // whenever buildHealth's release compile shared the build. AGP 9's
        // built-in Kotlin writes `built_in_kotlinc/<variant>/compile<Variant>Kotlin/classes`.
        val variantTrees = COVERAGE_VARIANTS.map { variant ->
            val cap = variant.replaceFirstChar { it.uppercaseChar() }
            variant to listOf(
                fileTree(layout.buildDirectory.dir("intermediates/javac/$variant/compile${cap}JavaWithJavac/classes")),
                fileTree(layout.buildDirectory.dir("intermediates/built_in_kotlinc/$variant/compile${cap}Kotlin/classes")),
            )
        }
        // The producers of those roots. A module has only one of the two
        // variants (`:app` is flavored, the libraries are not), and `matching`
        // simply finds nothing for the other.
        val compileTaskNames = COVERAGE_VARIANTS.flatMap { variant ->
            val cap = variant.replaceFirstChar { it.uppercaseChar() }
            listOf("compile${cap}Kotlin", "compile${cap}JavaWithJavac")
        }.toSet()
        dependsOn(tasks.matching { it.name in compileTaskNames })
        inputs.files(variantTrees.flatMap { it.second })
        outputs.dir(instrumentedDir)
        doLast {
            val dest = instrumentedDir.get().asFile
            val instrumenter = Instrumenter(OfflineInstrumentationAccessGenerator())
            variantTrees.forEach { (variant, trees) ->
                // Each variant is written to its own `instrumented/<variant>/`
                // subtree; each variant's test task prepends its own subtree,
                // so the mangled internal names never cross flavors.
                trees.forEach { tree ->
                    tree.matching { exclude(JACOCO_EXCLUDES) }.visit(object : FileVisitor {
                        override fun visitDir(dirDetails: FileVisitDetails) {}
                        override fun visitFile(fileDetails: FileVisitDetails) {
                            if (!fileDetails.name.endsWith(".class")) return
                            // The tree root is the class root, so the relative
                            // path is already the package path.
                            val inner = fileDetails.relativePath.pathString
                            val target = File(File(dest, variant), inner)
                            target.parentFile.mkdirs()
                            target.writeBytes(instrumenter.instrument(fileDetails.file.readBytes(), inner))
                        }
                    })
                }
            }
        }
    }

    // Offline instrumentation replaces the on-the-fly agent: disable the agent
    // (otherwise plain-JVM classes would be instrumented twice) and point the
    // offline runtime at the same exec file the report reads. The regex covers
    // the unflavored `testDebugUnitTest` and every flavored
    // `testObtainiumDebugUnitTest`/`testFossDebugUnitTest`/... that :app's
    // distribution dimension creates (issue #1133). The instrumented classpath
    // is prepended in configureCrossModuleCoverage's projectsEvaluated hook,
    // not here — AGP overwrites `classpath` after the convention plugin applies.
    tasks.withType<Test>().matching { it.name.matches(Regex("test.*DebugUnitTest")) }.configureEach {
        dependsOn(instrumentTask)
        extensions.configure<JacocoTaskExtension> {
            isEnabled = false
        }
        // One exec file per variant — they must not overwrite each other, and
        // the report merges the coverage variants.
        val execFile = layout.buildDirectory.file("jacoco/${name}.exec")
        systemProperty("jacoco-agent.destfile", execFile.get().asFile.absolutePath)
        // Issue #342/#357: the exec file is written by the forked test JVM's
        // offline JaCoCo runtime as a side effect, not by a task action, so it
        // was invisible to the build cache. A module whose tests were served
        // FROM-CACHE had its JUnit results restored but no exec file, so the
        // aggregated report merged only the re-run modules' data and Codecov
        // collapsed to ~5%. Declaring it as an (optional) output makes a
        // FROM-CACHE restore bring the exec file back too.
        outputs.file(execFile).optional()
    }

    dependencies {
        "testImplementation"("org.jacoco:org.jacoco.agent:$JACOCO_TOOL_VERSION:runtime")
    }

    tasks.register<JacocoReport>("jacocoTestReport") {
        group = "verification"
        description = "Generates a code coverage report from the module's coverage debug unit tests."
        // Only the coverage variants (issue #1133): `obtainiumDebug` for a
        // flavored module, plain `debug` for a library. Running the FOSS/Play
        // unit tests for their own sake is CI's job, not the report's.
        dependsOn(tasks.matching { it.name in COVERAGE_UNIT_TEST_TASKS })

        reports {
            xml.required.set(true)
            html.required.set(true)
        }

        val javaClasses = fileTree(layout.buildDirectory.dir("intermediates/javac")) {
            include(*COVERAGE_VARIANT_GLOBS)
            exclude(JACOCO_EXCLUDES)
        }
        val kotlinClasses = fileTree(layout.buildDirectory.dir("intermediates/built_in_kotlinc")) {
            include(*COVERAGE_VARIANT_GLOBS)
            exclude(JACOCO_EXCLUDES)
        }
        classDirectories.setFrom(files(javaClasses, kotlinClasses))
        sourceDirectories.setFrom(files("src/main/java", "src/main/kotlin"))
        executionData.setFrom(
            fileTree(layout.buildDirectory.get()) { include(*COVERAGE_EXEC_GLOBS) },
        )
    }

    configureCrossModuleCoverage()
}

/**
 * Wires offline coverage across module boundaries.
 *
 * A module's own `jacocoInstrumentDebug` task only instruments *its* classes,
 * but its Robolectric tests also load the classes of its project dependencies
 * (e.g. `feature:contacts` exercises `core:ui`'s editors and `core:model`'s
 * DTOs). Those dependency classes are loaded un-instrumented, so the coverage
 * is recorded nowhere and `core:ui`/`core:model`/`core:domain` report ~0%
 * despite being exercised by real, passing feature tests.
 *
 * Fix, applied once (guarded by a root extra property) after every project has
 * evaluated:
 *  - prepend every transitive project dependency's instrumented dir to each
 *    module's `testDebugUnitTest` classpath, and
 *  - merge the exec data of every module that (transitively) depends on a
 *    module into that module's `jacocoTestReport`, so the coverage is
 *    attributed to the module that owns the code rather than the module whose
 *    test happened to run it.
 *
 * Reports stay source-scoped (each module's report maps only its own
 * `src/main`), so merging a module's exec into a dependent's report cannot
 * double-count lines — a line is only ever reported by the module that owns it.
 * The only cost is that a single-module `:x:jacocoTestReport` now also runs the
 * tests of every module that depends on `x`.
 *
 * Note: this relies on `gradle.projectsEvaluated` + cross-project task wiring,
 * which is not compatible with Gradle's configuration cache / project
 * isolation. That's acceptable today — this build runs with both disabled —
 * but would need a different mechanism (e.g. an artifact transform) if either
 * is ever turned on.
 */
private fun Project.configureCrossModuleCoverage() {
    val marker = "mycorrhizal.jacoco.crossModuleWired"
    if (rootProject.extensions.extraProperties.has(marker)) return
    rootProject.extensions.extraProperties.set(marker, true)

    gradle.projectsEvaluated {
        val modules = rootProject.subprojects
            .filter { it.tasks.findByName("jacocoInstrumentDebug") != null }

        fun Project.transitiveProjectDeps(): Set<Project> {
            val result = linkedSetOf<Project>()
            val queue = ArrayDeque<Project>().apply { add(this@transitiveProjectDeps) }
            while (queue.isNotEmpty()) {
                val p = queue.removeFirst()
                p.configurations.flatMap { it.allDependencies }
                    .filterIsInstance<ProjectDependency>()
                    .map { rootProject.project(it.path) }
                    .forEach { dep -> if (result.add(dep)) queue.add(dep) }
            }
            result.remove(this@transitiveProjectDeps)
            return result
        }

        val forward = modules.associateWith { it.transitiveProjectDeps() }
        val reverse = modules.associateWith { mod ->
            modules.filter { mod in forward.getValue(it) }.toSet()
        }

        // A module can have several debug unit-test tasks (:app's
        // distribution flavors), so match them all rather than the one
        // unflavored name.
        fun Project.debugUnitTestTasks() = tasks.withType(Test::class.java)
            .matching { it.name.matches(Regex("test.*DebugUnitTest")) }

        modules.forEach { mod ->
            val testTasks = mod.debugUnitTestTasks()
            if (testTasks.isNotEmpty()) {
                val deps = forward.getValue(mod)
                val depInstrumentTasks = deps.mapNotNull { it.tasks.findByName("jacocoInstrumentDebug") }
                testTasks.configureEach {
                    // The module's OWN instrumented classes must be prepended
                    // HERE (projectsEvaluated), not in configureJacoco: AGP
                    // finalizes the test task's classpath after the convention
                    // plugin applies, so an earlier prepend is silently
                    // overwritten and the module's own classes run
                    // un-instrumented — 0% self coverage while its
                    // dependencies (prepended below) still record. Own classes
                    // go first so they win over any non-instrumented copy.
                    //
                    // Each variant has its own `instrumented/<variant>` subtree
                    // (Kotlin's per-variant internal-name mangling); a
                    // dependency may only have the unflavored `debug` subtree,
                    // and a non-existent classpath entry is simply ignored, so
                    // both are prepended.
                    val variant = name.removePrefix("test").removeSuffix("UnitTest")
                        .replaceFirstChar { it.lowercaseChar() }
                    val own = mod.layout.buildDirectory.dir("jacoco/instrumented/$variant").get().asFile
                    val depDirs = deps.flatMap { d ->
                        listOf(
                            d.layout.buildDirectory.dir("jacoco/instrumented/$variant").get().asFile,
                            d.layout.buildDirectory.dir("jacoco/instrumented/debug").get().asFile,
                        )
                    }
                    classpath = mod.files(listOf(own) + depDirs) + classpath
                    dependsOn(depInstrumentTasks)
                }
            }

            val report = mod.tasks.findByName("jacocoTestReport") as? JacocoReport
            if (report != null) {
                val contributors = reverse.getValue(mod) + mod
                report.executionData.setFrom(
                    contributors.map { c ->
                        c.fileTree(c.layout.buildDirectory.get().asFile) {
                            include(*COVERAGE_EXEC_GLOBS)
                        }
                    },
                )
                contributors.forEach { c ->
                    c.tasks.matching { it.name in COVERAGE_UNIT_TEST_TASKS }.forEach { report.dependsOn(it) }
                }
            }
        }

        // Issue #342: a single aggregated report for Codecov. The per-module
        // `jacocoTestReport` tasks each emit their own XML, and feeding all of
        // them to Codecov made it mis-merge the cross-module exec data — every
        // `feature/*` module reported 0% on the dashboard while the local
        // reports showed ~70%. A single report built from the same exec data
        // (all modules' classes + sources + merged exec) sidesteps Codecov's
        // multi-report merge entirely. Kept separate from the per-module tasks
        // so local HTML browsing per module still works.
        rootProject.pluginManager.apply("jacoco")
        rootProject.tasks.register<JacocoReport>("jacocoTestReportAggregated") {
            group = "verification"
            description = "Merges every module's offline-instrumented exec data into one JaCoCo XML/HTML report."
            dependsOn(modules.map { mod -> mod.tasks.matching { it.name in COVERAGE_UNIT_TEST_TASKS } })

            reports {
                xml.required.set(true)
                html.required.set(true)
            }

            classDirectories.setFrom(
                modules.flatMap { mod ->
                    listOf(
                        mod.fileTree(mod.layout.buildDirectory.dir("intermediates/javac")) {
                            include(*COVERAGE_VARIANT_GLOBS)
                            exclude(JACOCO_EXCLUDES)
                        },
                        mod.fileTree(mod.layout.buildDirectory.dir("intermediates/built_in_kotlinc")) {
                            include(*COVERAGE_VARIANT_GLOBS)
                            exclude(JACOCO_EXCLUDES)
                        },
                    )
                },
            )
            sourceDirectories.setFrom(
                modules.flatMap { mod ->
                    listOf(mod.fileTree("src/main/java"), mod.fileTree("src/main/kotlin"))
                },
            )
            executionData.setFrom(
                modules.map { mod ->
                    mod.fileTree(mod.layout.buildDirectory.get()) {
                        include(*COVERAGE_EXEC_GLOBS)
                    }
                },
            )
        }
    }
}

internal fun Project.libs(name: String): Any {
    val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
    val dependency = catalog.findLibrary(name)
        .orElseThrow { IllegalStateException("No catalog entry '$name'") }
        .get()
    return "${dependency.group}:${dependency.name}:${dependency.version}"
}
