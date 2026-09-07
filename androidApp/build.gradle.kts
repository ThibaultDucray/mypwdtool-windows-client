plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.compose")
}

// First Android beta (v1 scope, added 2026-09-04) — same feature set as the Windows desktop
// client (single vault, join-only sync, no Chrome/Edge extension — that's desktop-only), plain
// Jetpack Compose rather than Compose Multiplatform: desktopApp's UI leans on
// androidx.compose.ui.window's Window/Tray APIs which don't exist on Android, so there was no
// realistic UI code to share between the two even via the multiplatform Compose plugin — only
// :shared's non-UI logic (crypto/sync/vault) is actually shared, via the jvmAndAndroidMain
// source set (see shared/build.gradle.kts).
android {
    namespace = "fr.tducray.mypwdtool.android"
    compileSdk = 34

    defaultConfig {
        applicationId = "fr.tducray.mypwdtool.android"
        minSdk = 26
        targetSdk = 34
        // versionCode/versionName are Gradle's own build-config fields (separate from the
        // hand-kept APP_VERSION constant in AppVersion.kt — see that file's doc comment on why
        // it isn't read from BuildConfig instead); bump both together with every other platform's
        // version number.
        versionCode = 2
        versionName = "1.2"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            freeCompilerArgs.add("-opt-in=androidx.compose.material3.ExperimentalMaterial3Api")
        }
    }
}

dependencies {
    implementation(project(":shared"))

    implementation(platform("androidx.compose:compose-bom:2024.10.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.core:core-ktx:1.13.1")

    // Biometric vault unlock (fingerprint/face, gated by the Android Keystore key's own
    // setUserAuthenticationRequired — see BiometricVaultKeyStore.kt). BiometricPrompt requires a
    // FragmentActivity, hence MainActivity's superclass change alongside this.
    implementation("androidx.biometric:biometric:1.1.0")

    // Pure-Java QR code generation for the "Add a device" pairing-code display — matches
    // desktopApp's own choice for the same feature (see its build.gradle.kts comment).
    implementation("com.google.zxing:core:3.5.3")
}
