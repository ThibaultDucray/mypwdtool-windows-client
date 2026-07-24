plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
}

kotlin {
    // JVM target for now — simplest to get right first, buildable and testable identically on
    // macOS and Windows (a real practical win: core logic can be verified here without waiting
    // on the Windows machine at all). mingwX64() (a true native Windows binary) or Compose
    // Multiplatform Desktop (also JVM-based) come once this core is solid — see README.md.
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

    sourceSets {
        getByName("commonMain") {
            dependencies {
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
            }
        }
        getByName("jvmMain") {
            dependencies {
                // Pure-JDBC driver, no native compilation step required on our part — bundles
                // prebuilt native SQLite binaries per-platform internally and exposes a plain
                // JDBC API, which fits the "stay as close to plain JVM APIs as possible" principle.
                implementation("org.xerial:sqlite-jdbc:3.46.1.3")
            }
        }
        getByName("commonTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
            }
        }
    }
}
