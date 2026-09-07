plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.library")
    // Compose Multiplatform's *resources* library only — :shared has no Compose UI of its own
    // (that stays in androidApp's plain Jetpack Compose and desktopApp's Compose Desktop, which
    // don't share a UI layer at all). This plugin is what generates the typesafe Res.string.xxx
    // accessors from shared/src/commonMain/composeResources/values*/strings.xml below, so both
    // apps can consume the exact same translated strings instead of Android's strings.xml and a
    // separate desktop-only resource set duplicating every translation.
    id("org.jetbrains.compose")
    // Required alongside org.jetbrains.compose as of Kotlin 2.0 — even with no actual
    // @Composable code in this module, the resources plugin still needs the Compose compiler
    // plugin applied to generate Res.
    kotlin("plugin.compose")
}

kotlin {
    // JVM target for the desktop app (macOS/Windows/Linux). mingwX64() (a true native Windows
    // binary) or Compose Multiplatform Desktop (also JVM-based) come once this core is solid —
    // see README.md.
    jvm {
        // Pinned explicitly — otherwise Kotlin falls back to a guessed target when it doesn't
        // recognize a newer local JDK (harmless in practice, but noisy) and warns about it. Just
        // the bytecode target, not a toolchain requirement — doesn't force Gradle to go find or
        // download a specific JDK, compiles fine with whatever JDK is actually installed (26 on
        // this Mac, 21 on the Windows PC) as long as it's new enough to target 17-level bytecode.
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    // Added 2026-09-04 for the Android client (v1 scope: same feature set as the Windows client,
    // no Chrome/Edge extension — see project_roadmap.md). Of the ~2900 lines that existed in
    // jvmMain before this, only VaultDatabase.kt (java.sql/JDBC) and nativehost/* (the
    // Chrome-extension IPC host, out of Android's v1 scope) turned out to be genuinely
    // desktop-only — everything else (crypto, sync protocol/business logic, TOTP, models) is
    // plain Kotlin/javax.crypto/kotlinx and runs on Android unmodified, now living in the shared
    // jvmAndAndroidMain source set below. RelayAPIClient/FaviconService were ported from
    // java.net.http.HttpClient (desktop-only, and even there not recommended pre-JDK 21) to
    // java.net.HttpURLConnection specifically so they could move into that shared set too.
    androidTarget {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        val commonMain by getting {
            dependencies {
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
                // `api`, not `implementation` — androidApp/desktopApp need the generated Res
                // class and stringResource() on their own classpath via depending on :shared;
                // they don't apply the org.jetbrains.compose plugin themselves. compose.runtime
                // is required alongside resources — the Compose compiler plugin (activated by
                // kotlin("plugin.compose") above) fails immediately without it on the classpath,
                // even though this module has no actual @Composable functions of its own.
                api(compose.components.resources)
                api(compose.runtime)
            }
        }
        // Shared between the jvm (desktop) and android targets only — not part of the KMP
        // default hierarchy template, so wired manually via dependsOn. Everything here is plain
        // Kotlin/java.*/javax.* code that both a full JDK and Android's runtime provide
        // identically; nothing here should ever need expect/actual.
        val jvmAndAndroidMain by creating {
            dependsOn(commonMain)
        }
        val jvmMain by getting {
            dependsOn(jvmAndAndroidMain)
            dependencies {
                // Pure-JDBC driver, no native compilation step required on our part — bundles
                // prebuilt native SQLite binaries per-platform internally and exposes a plain
                // JDBC API, which fits the "stay as close to plain JVM APIs as possible"
                // principle. Desktop-only: Android has no java.sql/JDBC at all, which is why
                // VaultDatabase.kt (the one file that uses this) stays in jvmMain rather than
                // moving to jvmAndAndroidMain — androidMain has its own implementation instead,
                // built on android.database.sqlite.
                implementation("org.xerial:sqlite-jdbc:3.46.1.3")
            }
        }
        val androidMain by getting {
            dependsOn(jvmAndAndroidMain)
        }
        val commonTest by getting {
            dependencies {
                implementation(kotlin("test"))
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
            }
        }
    }
}

compose.resources {
    publicResClass = true
    packageOfResClass = "fr.tducray.mypwdtool.shared.resources"
}

android {
    namespace = "fr.tducray.mypwdtool.shared"
    compileSdk = 34
    defaultConfig {
        // 26 (Android 8.0), not the usual 21/24 floor — java.time.Instant (used throughout the
        // ported sync/vault code, unchanged from the desktop version) is only available without
        // core-library desugaring from API 26 on. Revisit with desugaring configured if wider
        // device coverage is needed later; not worth the extra build complexity for a first beta.
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
