import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
    kotlin("plugin.compose")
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
