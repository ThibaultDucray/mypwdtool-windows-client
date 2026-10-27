pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}

rootProject.name = "mypwdtool-windows-client"

include(":shared")
include(":desktopApp")
// :chromeHost (Kotlin/JVM native-messaging host) was replaced by the Go binary at
// ../chromehost-go 2026-10-27 — see desktopApp/build.gradle.kts's bundleChromeHost task doc
// comment for why. Left in the repo, detached from the build, until the Go version is verified
// end-to-end on real Windows + Chrome/Edge/Firefox; delete both this module and this comment once
// that's confirmed.
// include(":chromeHost")
include(":androidApp")
