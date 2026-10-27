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

// Builds the native-messaging host as a single static Go binary (source at ../chromehost-go,
// NOT the old :chromeHost Kotlin/JVM module — kept in the repo only until this is verified
// end-to-end on real Windows+Chrome, see its own module-level doc comment) and bundles it as a
// plain resource inside this app's own jar — NativeHostInstaller.kt extracts it to disk and
// points the Windows registry's NativeMessagingHosts key at the extracted binary on first launch.
//
// Switched from the Kotlin/JVM :chromeHost module to Go 2026-10-27: Chrome launches this process
// directly, and the Kotlin version needed a system-installed JRE just to start — reproduced live
// in Windows Sandbox (and by a customer report) as "Error when communicating with the native
// messaging host" on any machine without one, even though the main desktopApp itself needs no
// such thing (it bundles its own JRE via jpackage — see nativeDistributions below). A single
// static Go binary has no runtime dependency at all, and its near-instant cold start matters
// here specifically: Chrome spawns this process fresh for every single native-messaging call
// (see chromehost-go/main.go's doc comment), so JVM startup overhead was being paid on every
// autofill/save, not just once at app launch.
//
// Built from source via `go build` rather than cross-compiled and committed as a binary, so each
// platform's package build (this one included) always produces its own native binary from the
// same source — exactly like the Windows MSI/MSIX already only ever gets built by running Gradle
// ON Windows (see scripts/package-windows-msix.bat), not cross-compiled from macOS. Requires `go`
// on PATH on whichever machine runs this task (same expectation as the JDK already is).
val isWindowsHost = System.getProperty("os.name").lowercase().contains("win")
val chromeHostBinaryName = if (isWindowsHost) "chromeHost.exe" else "chromeHost"

// Resolves the `go` executable the same way the build already resolves makeappx.exe for MSIX
// packaging (scripts/package-windows-msix.bat): prefer whatever's on PATH, but PATH changes
// (e.g. right after installing Go) don't always reach an already-running Gradle daemon, so fall
// back to each OS's standard install location rather than forcing `./gradlew --stop` on every
// contributor who just installed Go.
fun resolveGoExecutable(): String {
    val onPath = System.getenv("PATH")
        ?.split(File.pathSeparator)
        ?.map { File(it, if (isWindowsHost) "go.exe" else "go") }
        ?.firstOrNull { it.exists() }
    if (onPath != null) return onPath.absolutePath
    val fallbacks = if (isWindowsHost) {
        listOf("C:\\Program Files\\Go\\bin\\go.exe")
    } else {
        listOf("/usr/local/go/bin/go", "/opt/homebrew/bin/go", "/usr/local/bin/go")
    }
    return fallbacks.firstOrNull { File(it).exists() }
        ?: "go" // last resort: let the OS shell resolve it and fail with a clear error if not found
}

val bundleChromeHost = tasks.register<Exec>("bundleChromeHost") {
    val srcDir = rootProject.layout.projectDirectory.dir("chromehost-go")
    val outDir = layout.buildDirectory.dir("resources/main/chromehost-dist/bin").get().asFile
    val outFile = File(outDir, chromeHostBinaryName)
    inputs.dir(srcDir)
    outputs.file(outFile)
    workingDir = srcDir.asFile
    doFirst { outDir.mkdirs() }
    commandLine(resolveGoExecutable(), "build", "-o", outFile.absolutePath, ".")
    doLast {
        // Defense-in-depth, same spirit as the old shebang check this replaces: fail the build
        // loudly (not a customer's machine) if `go build` somehow produced an empty/missing file.
        check(outFile.exists() && outFile.length() > 0) {
            "bundleChromeHost: $outFile is missing or empty after `go build` — packaging would " +
                "ship a broken native-messaging host."
        }
    }
}
tasks.named("processResources") {
    dependsOn(bundleChromeHost)
}

// Single source of truth for the installer version field — was a separate hardcoded "1.1.0"
// literal inside nativeDistributions, easy to forget to bump alongside APP_VERSION in
// VersionCheck.kt (see that file's own doc comment on keeping all platforms' version numbers in
// sync). Also referenced by renameWindowsInstaller below.
val appVersion = "1.8.2"
// Major.minor only (not the full 3-component appVersion) — matches what's shown to users
// elsewhere (e.g. Settings' About "beta $APP_VERSION") and the macOS Intel DMG script's own
// "-intel-mac" naming convention (windows-client/scripts/package-macos-intel-dmg.sh).
val majorMinorVersion = appVersion.split(".").take(2).joinToString(".")

compose.desktop {
    application {
        mainClass = "fr.tducray.mypwdtool.desktop.MainKt"

        // Silences JDK 21+'s native-access warning from sqlite-jdbc's native loader — the
        // restriction it's warning about only becomes enforced (not just logged) in a future
        // JDK; this just opts in early instead of letting it print on every run.
        jvmArgs += "--enable-native-access=ALL-UNNAMED"

        // Forces Skiko (Compose Desktop's rendering layer) to render in software instead of via
        // the GPU driver. Reported live (2026-08-05): a fatal EXCEPTION_ACCESS_VIOLATION crash
        // inside ig75icd64.dll — Intel's own OpenGL ICD graphics driver, crashing outside the JVM
        // entirely (native code, not catchable/fixable from Kotlin) — right after a sync poll
        // triggered a UI redraw. This is a known class of bug in some Intel integrated-GPU
        // drivers under Skia/OpenGL hardware acceleration, not specific to this app's code. This
        // app's UI (forms, lists, a QR code) has no real performance need for GPU acceleration,
        // so software rendering is a safe global default that avoids the whole class of
        // GPU-driver-specific crash rather than only working around this one reported machine.
        jvmArgs += "-Dskiko.renderApi=SOFTWARE"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb)
            packageName = "MyPwdTool"
            // jlink's default module detection (via jdeps static analysis) can't see
            // sqlite-jdbc's java.sql.Driver, which it loads via ServiceLoader/reflection at
            // runtime, not a static import — so the trimmed runtime image silently excludes
            // java.sql entirely. Confirmed live 2026-08-21: installed MSI throws
            // "java/sql/Driver" NoClassDefFoundError then "Failed to launch JVM" on startup.
            // includeAllModules avoids having to hand-maintain a module list that's fragile to
            // exactly this class of reflection-based dependency.
            includeAllModules = true
            // Installer version fields (MSI/.dmg/.deb) require MAJOR > 0 and reject any
            // non-numeric suffix, so "0.9.1"/"beta" can't be expressed here — that marketing
            // label lives in SettingsDialog.kt's About section instead, where free text is fine.
            packageVersion = appVersion

            // Same shield+padlock mark as the Swift app's AppIcon.appiconset, regenerated into
            // each platform's native icon format (iconutil for .icns, Pillow for .ico — see
            // project_windows_client_progress.md for how these were produced). This is the
            // packaged installer/app-bundle icon; the *running* window/dock/taskbar icon is set
            // separately in Main.kt via Window(icon = ...), using the transparent logo variant.
            macOS { iconFile.set(project.file("icons/mypwdtool.icns")) }
            windows {
                iconFile.set(project.file("icons/mypwdtool.ico"))
                // Without these, jpackage's --win-shortcut/--win-menu flags never get passed —
                // confirmed live 2026-08-21: MSI installed files into Program Files correctly but
                // created no desktop shortcut or Start Menu entry at all.
                shortcut = true
                menuGroup = "MyPwdTool"
                // Without a FIXED upgradeUuid, jpackage generates a new random one on every
                // build, so Windows Installer treats each MSI as an unrelated product and
                // refuses to install over an existing one ("Another version of this product is
                // already installed") instead of offering an in-place upgrade — confirmed live
                // 2026-09-04. This value must never change once set, or every future release
                // breaks upgrades from anything built before the change the same way.
                upgradeUuid = "E41D5795-0EB2-424B-918C-F218712A0337"
            }
            linux { iconFile.set(project.file("icons/mypwdtool.png")) }
        }
    }
}

// jpackage's own MSI naming is just "<packageName>-<packageVersion>.msi" — ambiguous once
// distributed alongside a same-version-numbered macOS build (see the Intel DMG script's
// "-intel-mac" suffix). Renames in place after packageMsi runs, rather than a Copy task, so
// there's exactly one MSI in the output directory, not a duplicate under two names.
tasks.register("renameWindowsInstaller") {
    dependsOn("packageMsi")
    doLast {
        val msiDir = layout.buildDirectory.dir("compose/binaries/main/msi").get().asFile
        msiDir.listFiles { f -> f.extension == "msi" }?.forEach { f ->
            val target = File(msiDir, "MyPwdTool-$majorMinorVersion-windows.msi")
            if (f.name != target.name) {
                f.copyTo(target, overwrite = true)
                f.delete()
            }
        }
    }
}
// Compose Desktop only registers packageMsi when actually running on Windows (jpackage can't
// build a Windows installer from macOS/Linux even though targetFormats lists Msi for all hosts)
// — tasks.named() eagerly resolves and would fail the whole build script's evaluation on
// non-Windows hosts (confirmed live 2026-09-03, broke every :desktopApp task on macOS).
// tasks.matching{}.configureEach{} is lazy and simply matches nothing where packageMsi doesn't
// exist, so cross-platform dev machines building other targets are unaffected.
tasks.matching { it.name == "packageMsi" }.configureEach { finalizedBy("renameWindowsInstaller") }
