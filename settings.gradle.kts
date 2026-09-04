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
include(":chromeHost")
include(":androidApp")
