import com.android.build.api.artifact.SingleArtifact
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// My Digital Wellbeing (phase 2b): screen time and reminders, out of the main app. Works fully without an account;
// signed in (the main app's sign-in, or this app's own), the person may turn on everyday sync with the account's server.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Every permission in the merged manifest must be listed here. Adding one needs the owner's yes.
val allowedPermissions = setOf(
    "com.onelifestack.wellbeing.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
    // INTERNET: everyday sync with the account's server and this app's own sign-in, once the person turns them on.
    "android.permission.INTERNET",
    // WAKE_LOCK: WorkManager (the 15-minute usage read) holds a wake lock while a job runs.
    "android.permission.WAKE_LOCK",
    // RECEIVE_BOOT_COMPLETED: WorkManager keeps the periodic read scheduled after a restart, and the reminder alarm is
    // re-armed at once (ReminderBootReceiver).
    "android.permission.RECEIVE_BOOT_COMPLETED",
    // PACKAGE_USAGE_STATS: Usage Access, granted by the person in system settings after a plain reason screen.
    "android.permission.PACKAGE_USAGE_STATS",
    // POST_NOTIFICATIONS: reminders (Android 13+), asked for in onboarding after a reason, skippable.
    "android.permission.POST_NOTIFICATIONS",
    // The OneLifeStack account service's signature permission: this app borrows the phone's account (AccountClient).
    "com.onelifestack.permission.ACCOUNT",
)

// The servers for debug builds, from the Gradle properties `olsServerUrl` and `olsAccountsUrl` (e.g. in
// ~/.gradle/gradle.properties): this repository is public, so no machine's name is ever written here. Unset: none.
fun httpsProperty(name: String): String = (findProperty(name) as String?).orEmpty().trim().also {
    require(it.isEmpty() || it.startsWith("https://")) { "$name must be https" }
}
val debugServerUrl = httpsProperty("olsServerUrl")
val debugAccountsUrl = httpsProperty("olsAccountsUrl")

android {
    namespace = "com.onelifestack.wellbeing"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.onelifestack.wellbeing"
        minSdk = 26
        targetSdk = 36
        versionCode = 10000 // MAJOR*10000 + MINOR*100 + PATCH
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        // The account's server (everyday sync) and accounts host (sign-in). Release (and the beta built from it) use the
        // production servers (owner, 14 Dec 2026): public product names, not a machine's; debug takes them from Gradle.
        debug {
            buildConfigField("String", "SERVER_URL", "\"$debugServerUrl\"")
            buildConfigField("String", "ACCOUNTS_URL", "\"$debugAccountsUrl\"")
        }
        release {
            buildConfigField("String", "SERVER_URL", "\"https://wellbeing.onelifestack.com\"")
            buildConfigField("String", "ACCOUNTS_URL", "\"https://accounts.onelifestack.com\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // The phone-only beta APK on the marketing page (scripts/sign-wellbeing-beta.sh), signed with its own beta key.
        // Same as release, but src/beta/AndroidManifest.xml drops the shared ACCOUNT permission: a second definition
        // under another key would block installing it beside any suite-signed OneLifeStack app (and them beside it).
        create("beta") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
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
    // Robolectric (owner's yes, 6 Dec 2026): the Android-wiring tests (SharedPreferences) run on the JVM
    testOptions { unitTests.isIncludeAndroidResources = true }
    lint { warningsAsErrors = false; abortOnError = true; disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable") }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    // The Keystore-wrapped secrets store (its own file and alias here), and the phone's account: the main app's
    // sign-in borrowed through its account service, else this app's own browser sign-in (PKCE).
    implementation(project(":account"))
    // The contract types, HLC and record shapes this app shares with the main app, and the HTTP client (OkHttp).
    implementation(project(":core"))
    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons.core)
    implementation(libs.coroutines.android)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    // Screen time and reminders kept in Room, encrypted on disk by SQLCipher (key wrapped by the Keystore), read by a
    // 15-minute WorkManager job.
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.sqlcipher)
    implementation(libs.work.runtime)
    // As in :app: lift old transitive versions to the ones the app already resolves.
    constraints {
        implementation(libs.okio)
        implementation(libs.kotlin.stdlib.jdk8)
    }
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // The JVM org.json: android.jar's copy is a stub in unit tests.
    testImplementation(libs.org.json)
    // Android pieces on the JVM (the owner approved Robolectric on 6 Dec 2026), as in :account
    testImplementation(libs.robolectric)
    // Compose UI tests under Robolectric (PR #31 ruling 2: the notice at 360x640 dp and font scale 2.0). The test
    // manifest adds the empty host activity to debug builds only.
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    // lifts its androidx.test pieces to the versions the instrumented tests already use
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
