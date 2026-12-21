plugins {
    id("mycorrhizal.android.library")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.mycorrhizal.crm.model"

    sourceSets {
        getByName("test") {
            // Issue #3870: the shared link-type matching vectors at
            // /testdata/link-type-matching.json are the single canonical copy both the
            // backend and Android read, so the matchers cannot silently drift.
            resources.directories += "../../../testdata"
        }
    }
}

dependencies {
    api(libs.moshi)
    implementation(libs.moshi.kotlin)
    ksp(libs.moshi.kotlin.codegen)
}
