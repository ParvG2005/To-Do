plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("co.touchlab.skie")
}
kotlin {
    jvmToolchain(17)
    android {
        namespace = "daylight.scheduler"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        minSdk = 34
    }
    jvm()
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "DaylightShared"
            isStatic = true
            binaryOption("bundleId", "daylight.shared")
            freeCompilerArgs += "-Xoverride-konan-properties=minVersion.ios=17.0"
            export(project(":shared:core"))
            export(project(":shared:store"))
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(project(":shared:core"))
            api(project(":shared:store"))
        }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}


skie {
    analytics {
        enabled.set(false)
        disableUpload.set(true)
    }
}
