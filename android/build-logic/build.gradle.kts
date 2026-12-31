plugins {
    `kotlin-dsl`
}

gradlePlugin {
    plugins {
        register("mycorrhizal.android.application") {
            id = "mycorrhizal.android.application"
            implementationClass = "com.mycorrhizal.crm.buildlogic.MycorrhizalAndroidApplicationPlugin"
        }
        register("mycorrhizal.android.library") {
            id = "mycorrhizal.android.library"
            implementationClass = "com.mycorrhizal.crm.buildlogic.MycorrhizalAndroidLibraryPlugin"
        }
        register("mycorrhizal.android.hilt") {
            id = "mycorrhizal.android.hilt"
            implementationClass = "com.mycorrhizal.crm.buildlogic.MycorrhizalAndroidHiltPlugin"
        }
        register("mycorrhizal.dependency-analysis") {
            id = "mycorrhizal.dependency-analysis"
            implementationClass = "com.mycorrhizal.crm.buildlogic.MycorrhizalDependencyAnalysisPlugin"
        }
    }
}

dependencies {
    implementation("com.android.tools.build:gradle:9.5.1")
    // Compile the convention plugins against KGP 2.5.0, but keep it off the
    // plugin runtime classpath: as `implementation` it silently resolved every
    // module's Kotlin compiler up to 2.5.0 while the version catalog still
    // pins 2.4.21. CodeQL's Kotlin extractor and JaCoCo 0.8.14 cannot consume
    // Kotlin 2.5 bytecode yet, so the catalog's 2.4.21 plugin stays the one
    // that runs until those tools support 2.5.
    compileOnly("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
    implementation("org.jetbrains.kotlin.plugin.compose:org.jetbrains.kotlin.plugin.compose.gradle.plugin:2.4.21")
    implementation("com.google.devtools.ksp:com.google.devtools.ksp.gradle.plugin:2.3.16")
    implementation("com.google.dagger:hilt-android-gradle-plugin:2.60.1")
    // Issue #358: detekt applied to every module from the convention plugins
    // (see MycorrhizalAndroid{Application,Library}Plugin); version kept in
    // sync with the catalog [versions].detekt / [plugins].detekt alias.
    implementation("dev.detekt:detekt-gradle-plugin:2.0.0-alpha.8")
    // Issue #268: org.gradle.test-retry (retries failed Robolectric unit tests
    // in CI so a flake doesn't fail the required check). On the convention
    // plugin classpath so AndroidConfig can apply it to every module.
    implementation(libs.gradle.test.retry.plugin)
    // JaCoCo offline instrumentation (Robolectric sandbox coverage): the core
    // Instrumenter runs inside the convention plugin's custom instrument task.
    // Same version as AndroidConfig.kt JACOCO_TOOL_VERSION (Java 25 support).
    implementation("org.jacoco:org.jacoco.core:0.8.14")
    // Issue #1908: dependency hygiene. On this classpath (not the settings one)
    // because AGP and the Kotlin plugins are already here; the convention
    // plugins apply it to every Android module.
    implementation(libs.dependency.analysis.gradle.plugin)
}
