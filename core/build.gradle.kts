import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Phase 2b: what :app and the screen-time and reminders app share. The contract types (envelopes, crypto, JSON,
// pairing, recovery code), the record merge and the records' store interface, and the HTTP client. Pure Kotlin
// over BouncyCastle and OkHttp; no Android UI, no storage.
plugins {
    id("com.android.library")
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.onelifestack.core"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // The contract vector test runs on the JVM here and on devices from :app's androidTest (which adds this folder
    // and the vectors), so each device's own JCA (AES-GCM, HMAC) and the bundled BouncyCastle meet the shared vectors.
    sourceSets {
        getByName("test") { java.srcDir("src/sharedTest/kotlin") }
    }
    lint { warningsAsErrors = false; abortOnError = true; disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable") }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    // X25519 and Ed25519 for the screen-time contract: the platform lacks them below API 31/33 (minSdk 26).
    implementation(libs.bcprov)
    // Http's public signatures use OkHttp types.
    api(libs.okhttp)
    implementation(libs.coroutines.android)
    // As in :app: lift old transitive versions to the ones the app already resolves.
    constraints {
        implementation(libs.okio)
        implementation(libs.kotlin.stdlib.jdk8)
    }
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // The JVM org.json: android.jar's copy is a stub in unit tests.
    testImplementation(libs.org.json)
    // HttpBearerTest drives the real token holder.
    testImplementation(project(":account"))
}
