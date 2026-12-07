import com.android.build.api.artifact.SingleArtifact
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Every permission in the merged manifest must be listed here. Adding one needs the owner's yes.
// INTERNET: sync with the account's server; CAMERA: Devices → Scan a code (owner's phase 2b brief, 2026-12-01).
val allowedPermissions = setOf(
    "com.onelifestack.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
    "android.permission.INTERNET",
    "android.permission.CAMERA",
    // WAKE_LOCK: WorkManager (phase 3, the 15-minute usage read) holds a wake lock while a job runs.
    "android.permission.WAKE_LOCK",
    // RECEIVE_BOOT_COMPLETED: WorkManager keeps the periodic usage read scheduled after a restart, and the reminder
    // alarm is re-armed at once (ReminderBootReceiver, PR #19 review timing 4).
    "android.permission.RECEIVE_BOOT_COMPLETED",
    // PACKAGE_USAGE_STATS: Usage Access, granted by the person in system settings after a plain reason screen.
    "android.permission.PACKAGE_USAGE_STATS",
    // POST_NOTIFICATIONS: reminders (Android 13+), asked for in onboarding after a reason, skippable.
    "android.permission.POST_NOTIFICATIONS",
)

// The accounts host for debug builds (phase 1b), from the Gradle property `olsAccountsUrl` (e.g. in
// ~/.gradle/gradle.properties): this repository is public, so the machine's name is never written here.
// Unset: the build has no accounts host and Sign in says so.
val debugAccountsUrl: String = (findProperty("olsAccountsUrl") as String?).orEmpty().trim().also {
    require(it.isEmpty() || it.startsWith("https://")) { "olsAccountsUrl must be https" }
}

android {
    namespace = "com.onelifestack.android"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.onelifestack.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 100 // MAJOR*10000 + MINOR*100 + PATCH
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        // The server is a build setting (plan 4): the homelab snapshot for debug; release has none until the owner
        // names the production server.
        // ACCOUNTS_URL (phase 1b): the accounts host, issuer of the browser sign-in (debugAccountsUrl above).
        debug {
            buildConfigField("String", "SERVER_URL", "\"https://homelab.tail38d2ad.ts.net:8445\"")
            buildConfigField("String", "ACCOUNTS_URL", "\"$debugAccountsUrl\"")
        }
        release {
            buildConfigField("String", "SERVER_URL", "\"\"")
            buildConfigField("String", "ACCOUNTS_URL", "\"\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // The contract vector test (in :core) runs on the JVM and on devices, so each device's own JCA (AES-GCM, HMAC)
    // and the bundled BouncyCastle are checked against the shared vectors.
    sourceSets {
        getByName("androidTest") {
            java.srcDir("../core/src/sharedTest/kotlin")
            resources.srcDir("../core/src/test/resources")
        }
    }
    // Robolectric (owner's yes, 2026-12-06) runs the handover provider's and the handed-over mark's tests
    testOptions { unitTests.isIncludeAndroidResources = true }
    lint { warningsAsErrors = false; abortOnError = true; disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable") }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    // Phase 1b: browser sign-in, the token holder and the service other OneLifeStack apps bind (own module).
    implementation(project(":account"))
    // Phase 2b: what this app shares with the screen-time and reminders app (contract, record merge, HTTP).
    implementation(project(":core"))
    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    // X25519 and Ed25519 for the screen-time contract: the platform lacks them below API 31/33 (minSdk 26).
    // Lightweight API only; no JCA provider is registered.
    implementation(libs.bcprov)
    // Phase 2b (owner's brief): HTTP, coroutines, splash, the camera (CameraX) and ZXing, which both draws and reads
    // the pairing QR. No ML Kit: it brings Google's datatransport usage logging (owner ruling, phase 2c).
    implementation(libs.okhttp)
    implementation(libs.coroutines.android)
    implementation(libs.core.splashscreen)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.zxing.core)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    // Phase 3 (plan 4): screen time kept in Room, encrypted on disk by SQLCipher (key wrapped by the Keystore), read
    // by a 15-minute WorkManager job.
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.sqlcipher)
    implementation(libs.work.runtime)
    // OkHttp 4.12 (and its okio 3.6) ask for an old kotlin-stdlib-jdk8, CameraX for exifinterface 1.3.2: lift them to
    // current versions (the Kotlin 2.x jdk8 artifact is an empty shim). CameraX's camera-view asks for appcompat
    // 1.1.0 / fragment 1.1.0: lifted to the versions ML Kit used to pull in (the ones in the offline cache).
    constraints {
        implementation(libs.okio)
        implementation(libs.kotlin.stdlib.jdk8)
        implementation(libs.exifinterface)
        implementation(libs.appcompat)
        implementation(libs.fragment)
    }
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // The JVM org.json: android.jar's copy is a stub in unit tests.
    testImplementation(libs.org.json)
    testImplementation(libs.robolectric)
    // Compose semantics tests under Robolectric (as in :wellbeing): the test manifest adds the empty host activity to
    // debug builds only, so these tests live in src/testDebug.
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.test.core)
    testImplementation(libs.test.junit)
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.junit)
    androidTestImplementation(libs.test.core)
}

abstract class VerifyPermissionsTask : DefaultTask() {
    @get:InputFile abstract val manifest: RegularFileProperty
    @get:Input abstract val allowed: SetProperty<String>
    @get:OutputFile abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val found = Regex("""<uses-permission(?:-sdk-23)?\s[^>]*android:name="([^"]+)"""")
            .findAll(manifest.get().asFile.readText()).map { it.groupValues[1] }.toSet()
        val extra = found - allowed.get()
        if (extra.isNotEmpty()) throw GradleException("Permissions not in allowedPermissions: $extra")
        report.get().asFile.writeText(found.joinToString("\n"))
    }
}

androidComponents {
    onVariants { variant ->
        val cap = variant.name.replaceFirstChar { it.uppercase() }
        val t = tasks.register<VerifyPermissionsTask>("verify${cap}Permissions") {
            manifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            allowed.set(allowedPermissions)
            report.set(layout.buildDirectory.file("reports/permissions/${variant.name}.txt"))
        }
        tasks.matching { it.name == "assemble$cap" || it.name == "bundle$cap" || it.name == "check" }.configureEach { dependsOn(t) }
    }
}
