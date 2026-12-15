plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.library")
    id("app.cash.sqldelight")
}

kotlin {
    jvmToolchain(17)
    androidTarget()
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
        jvmMain.dependencies { implementation("app.cash.sqldelight:sqlite-driver:2.2.1") }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}
android {
    namespace = "daylight.store"
    compileSdk = 35
    defaultConfig { minSdk = 34 }
}
sqldelight {
    databases {
        create("DaylightDatabase") {
            packageName.set("daylight.db")
        }
    }
}
