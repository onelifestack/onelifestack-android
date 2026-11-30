import com.android.build.api.artifact.SingleArtifact
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Every permission in the merged manifest must be listed here. Adding one needs the owner's yes.
val allowedPermissions = setOf("com.onelifestack.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")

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
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    // The contract vector test runs on the JVM and on devices, so each device's own JCA (AES-GCM, HMAC) and the
    // bundled BouncyCastle are checked against the shared vectors.
    sourceSets {
        getByName("test") { java.srcDir("src/sharedTest/kotlin") }
        getByName("androidTest") {
            java.srcDir("src/sharedTest/kotlin")
            resources.srcDir("src/test/resources")
        }
    }
    lint { warningsAsErrors = false; abortOnError = true; disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable") }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    // X25519 and Ed25519 for the screen-time contract: the platform lacks them below API 31/33 (minSdk 26).
    // Lightweight API only; no JCA provider is registered.
    implementation(libs.bcprov)
    testImplementation(libs.junit)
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
