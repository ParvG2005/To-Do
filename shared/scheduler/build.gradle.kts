plugins {
    kotlin("multiplatform")
    id("com.android.library")
    id("co.touchlab.skie")
}
kotlin {
    jvmToolchain(17)
    androidTarget()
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

android {
    namespace = "daylight.scheduler"
    compileSdk = 35
    defaultConfig { minSdk = 34 }
}

skie {
    analytics {
        enabled.set(false)
        disableUpload.set(true)
    }
}
