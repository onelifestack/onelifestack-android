import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Phase 1b (accounts plan): browser sign-in (PKCE), the token holder and "sign in once per phone" for every
// OneLifeStack app. No new library: PKCE is a few lines over OkHttp, which the app already ships.
plugins {
    id("com.android.library")
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.onelifestack.account"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { aidl = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
    lint { warningsAsErrors = false; abortOnError = true; disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable") }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(libs.core.ktx)
    implementation(libs.okhttp)
    implementation(libs.coroutines.android)
    // As in :app: lift old transitive versions to the ones the app already resolves.
    constraints {
        implementation(libs.okio)
        implementation(libs.kotlin.stdlib.jdk8)
        implementation("androidx.lifecycle:lifecycle-runtime:${libs.versions.lifecycle.get()}")
        implementation("androidx.profileinstaller:profileinstaller:1.4.0")
    }
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.org.json)
    testImplementation(libs.robolectric)
}
