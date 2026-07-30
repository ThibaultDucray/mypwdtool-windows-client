import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.add("-opt-in=androidx.compose.material3.ExperimentalMaterial3Api")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    // Pure-Java QR code generation for the "Add a device" pairing-code display — no native
    // dependency, fits the "stay plain JVM" principle. Swift's equivalent (QRCodeView) uses
    // CoreImage's CIFilter.qrCodeGenerator, which has no JVM/cross-platform counterpart.
    implementation("com.google.zxing:core:3.5.3")
    // For the update-check endpoint's tiny JSON response — :shared already depends on this but
    // only as `implementation`, which doesn't expose it to desktopApp's own compile classpath.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
}

// Bundles the :chromeHost native-messaging host's runnable distribution (its own launcher
// script + jars, produced by the `application` plugin's installDist) as a plain resource inside
// this app's own jar — NativeHostInstaller.kt extracts it to disk and points the Windows
// registry's NativeMessagingHosts key at the extracted chromeHost.bat on first launch. Kept as a
// bundled resource rather than a separate installer-bundled artifact for now, since Compose
// Desktop's jpackage-based nativeDistributions packaging has no built-in hook for shipping a
// second, unrelated executable alongside the main app — see project_roadmap.md memory's
// 2026-07-29 Windows Chrome extension scoping note.
val bundleChromeHost = tasks.register<Copy>("bundleChromeHost") {
    dependsOn(":chromeHost:installDist")
    from(project(":chromeHost").layout.buildDirectory.dir("install/chromeHost"))
    into(layout.buildDirectory.dir("resources/main/chromehost-dist"))
}
tasks.named("processResources") {
    dependsOn(bundleChromeHost)
}

compose.desktop {
    application {
        mainClass = "fr.tducray.mypwdtool.desktop.MainKt"

        // Silences JDK 21+'s native-access warning from sqlite-jdbc's native loader — the
        // restriction it's warning about only becomes enforced (not just logged) in a future
        // JDK; this just opts in early instead of letting it print on every run.
        jvmArgs += "--enable-native-access=ALL-UNNAMED"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb)
            packageName = "MyPwdTool"
            // Installer version fields (MSI/.dmg/.deb) require MAJOR > 0 and reject any
            // non-numeric suffix, so "0.9.1"/"beta" can't be expressed here — that marketing
            // label lives in SettingsDialog.kt's About section instead, where free text is fine.
            packageVersion = "1.0.0"

            // Same shield+padlock mark as the Swift app's AppIcon.appiconset, regenerated into
            // each platform's native icon format (iconutil for .icns, Pillow for .ico — see
            // project_windows_client_progress.md for how these were produced). This is the
            // packaged installer/app-bundle icon; the *running* window/dock/taskbar icon is set
            // separately in Main.kt via Window(icon = ...), using the transparent logo variant.
            macOS { iconFile.set(project.file("icons/mypwdtool.icns")) }
            windows { iconFile.set(project.file("icons/mypwdtool.ico")) }
            linux { iconFile.set(project.file("icons/mypwdtool.png")) }
        }
    }
}
