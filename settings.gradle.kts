pluginManagement {
    repositories {
        mavenCentral()
        google()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}
rootProject.name = "Daylight"
include(":shared:core", ":shared:store", ":shared:scheduler")

include(":androidApp")
include(":androidBenchmark")
