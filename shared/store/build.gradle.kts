plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.kotlin.multiplatform.library")
    id("app.cash.sqldelight")
}

kotlin {
    jvmToolchain(17)
    android {
        namespace = "daylight.store"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        minSdk = 34
        withDeviceTestBuilder { sourceSetTreeName = "test" }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }
    jvm()
    iosArm64()
    iosSimulatorArm64()
    sourceSets {
        commonMain.dependencies {
            api(project(":shared:core"))
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("app.cash.sqldelight:coroutines-extensions:2.2.1")
        }
        iosMain.dependencies { implementation("app.cash.sqldelight:native-driver:2.2.1") }
        androidMain.dependencies { implementation("app.cash.sqldelight:android-driver:2.2.1") }
        getByName("androidDeviceTest").dependencies {
            implementation(kotlin("test"))
            implementation("androidx.test:runner:1.7.0")
            implementation("androidx.test.ext:junit:1.3.0")
        }
        jvmMain.dependencies { implementation("app.cash.sqldelight:sqlite-driver:2.2.1") }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}
sqldelight {
    databases {
        create("DaylightDatabase") {
            packageName.set("daylight.db")
        }
    }
}
