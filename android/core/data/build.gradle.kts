plugins {
    id("mycorrhizal.android.library")
    id("mycorrhizal.android.hilt")
    id("com.google.devtools.ksp")
    id("pl.droidsonroids.pitest")
}

android {
    namespace = "com.mycorrhizal.crm.data"

    // Issue #480: exportSchema is on (AppDatabase) so Room writes a versioned
    // JSON schema here on every compile. That JSON is what `MigrationTestHelper`
    // needs to build a historical "before" database for a migration test, and
    // what `onValidateSchema` compares a migration's end state against — so the
    // committed files are the real regression net for the current and every
    // future migration, not just documentation. Exposed to both `test` (Robolectric)
    // and `androidTest` (device) source sets since either could host a
    // MigrationTestHelper-based test.
    sourceSets {
        getByName("test") {
            assets.directories += "schemas"
            // Issue #963: the shared PhoneKey vector table at /testdata/phonekey-vectors
            // (repo root) is the single canonical copy both the backend test and Android's
            // PhoneKeyVectorTest read, so the two ports can't silently drift. Added to the
            // test classpath directly rather than duplicated into src/test/resources.
            resources.directories += "../../../testdata/phonekey-vectors"
        }
        getByName("androidTest").assets.directories += "schemas"
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    api(project(":core:domain"))
    api(project(":core:network"))
    api(project(":core:model"))

    implementation(libs.hilt.android)
    ksp(libs.hilt.android.compiler)
    implementation(libs.androidx.core.ktx)

    api(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    // Issue #385: whole-DB encryption of the Room mirror via SQLCipher.
    implementation(libs.sqlcipher.android)

    implementation(libs.androidx.datastore.preferences)
    // Issue #4555: the keysets behind openEncryptedPreferences.
    implementation(libs.tink.android)
    // Issue #722: the device-posture check (BiometricManager) behind the
    // opt-in app-lock capability.
    implementation(libs.androidx.biometric)
    // Issue #1293 / ADR 0034: the platform Credential Manager behind the
    // PasskeyCredentialClient seam. The GMS-backed provider is flavor-scoped in :app.
    implementation(libs.androidx.credentials)
    // Issue #722: ProcessLifecycleOwner drives the app-lock grace period from
    // true process background/foreground transitions.
    implementation(libs.androidx.lifecycle.process)
    runtimeOnly(libs.kotlinx.coroutines.android)
    api(libs.moshi)
    api(libs.kotlinx.datetime)
    implementation(libs.moshi.kotlin)
    ksp(libs.moshi.kotlin.codegen)

    testImplementation(libs.kotlinx.coroutines.test)
    // Issue #1265: the attach coordinator is tested at the wire level against two servers.
    testImplementation(libs.mockwebserver)
    testImplementation(project(":core:testing"))
}

// Issue #3505: non-gating mutation testing on a bounded target set — the pure
// normalization/codec/draft helpers with fast JVM tests, not the Room/network
// repositories (whose Robolectric suites would make a mutant run hour-long).
// Thresholds stay at 0: the nightly reports a score, it does not gate. See
// android/AGENTS.md for the recorded baseline and the gating decision.
pitest {
    targetClasses.set(
        setOf(
            "com.mycorrhizal.crm.data.local.PhoneKey",
            "com.mycorrhizal.crm.data.local.LocalServerHost",
            "com.mycorrhizal.crm.data.local.Converters",
            "com.mycorrhizal.crm.data.share.ShareDraft",
        ),
    )
    targetTests.set(
        setOf(
            "com.mycorrhizal.crm.data.local.PhoneKeyTest",
            "com.mycorrhizal.crm.data.local.LocalServerHostTest",
            "com.mycorrhizal.crm.data.local.ConvertersTest",
            "com.mycorrhizal.crm.data.share.ShareDraftTest",
        ),
    )
    threads.set(2)
    outputFormats.set(setOf("HTML", "XML"))
    timestampedReports.set(false)
    exportLineCoverage.set(true)
    mutationThreshold.set(0)
    coverageThreshold.set(0)
    failWhenNoMutations.set(true)
    // JUnit 4 only; see :core:network's comment on the Gradle 9 detached-
    // configuration conflict this avoids.
    addJUnitPlatformLauncher.set(false)
}

// Issue #385: the sqlcipher-android AAR's native libsqlcipher.so is merged
// into APKs only — a JVM unit test never sees it, so `System.loadLibrary`
// fails ("no sqlcipher in java.library.path"). Robolectric tests need the
// host-ABI .so on java.library.path (a flat dir; the AAR's ABI-subdir layout
// is an Android packaging convention the JVM does not honor). Extract the
// host ABI's .so flat into build/sqlcipher-native and expose that dir.
val hostAbi = if (System.getProperty("os.arch").contains("aarch64")) "arm64-v8a" else "x86_64"

val sqlcipherAar = configurations.detachedConfiguration(
    dependencies.create("net.zetetic:sqlcipher-android:${libs.versions.sqlcipher.get()}"),
).files.filter { it.extension == "aar" }.single()

val extractSqlcipherNative = tasks.register<Sync>("extractSqlcipherNative") {
    from(zipTree(sqlcipherAar)) {
        include("jni/$hostAbi/libsqlcipher.so")
        eachFile { relativePath = RelativePath(true, name) }
    }
    into(layout.buildDirectory.dir("sqlcipher-native"))
}

tasks.withType<Test>().configureEach {
    dependsOn(extractSqlcipherNative)
    systemProperty("java.library.path", layout.buildDirectory.dir("sqlcipher-native").get().asFile.absolutePath)
}

// SessionEndingCallersGuardTest reads every module's production sources; declare them so a
// change there re-runs the test instead of reusing a cached pass.
tasks.withType<Test>().configureEach {
    inputs.files(
        fileTree("../..") {
            include("app/src/*/kotlin/**/*.kt", "core/*/src/*/kotlin/**/*.kt")
            include("feature/*/src/*/kotlin/**/*.kt")
        }
    )
        .withPropertyName("sessionEndingSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
