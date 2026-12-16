plugins {
    id("com.android.application")
    kotlin("plugin.compose")
    id("io.github.takahirom.roborazzi") version "1.82.0"
}

android {
    namespace = "com.parvg.daylight"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.parvg.daylight"
        minSdk = 34
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        val filePath = providers.environmentVariable("DAYLIGHT_KEYSTORE").orNull
        if (!filePath.isNullOrBlank()) create("upload") {
            storeFile = file(filePath)
            storePassword = providers.environmentVariable("DAYLIGHT_STORE_PASSWORD").get()
            keyAlias = providers.environmentVariable("DAYLIGHT_KEY_ALIAS").get()
            keyPassword = providers.environmentVariable("DAYLIGHT_KEY_PASSWORD").get()
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".ckpt17" }
        create("benchmark") {
            initWith(getByName("release"))
            applicationIdSuffix = ".benchmark"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            isDebuggable = false
        }
        release {
            signingConfig = if (providers.gradleProperty("daylight.testSigning").orNull == "true")
                signingConfigs.getByName("debug") else signingConfigs.findByName("upload")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    packaging { resources.excludes += setOf("META-INF/LICENSE.md","META-INF/LICENSE-notice.md") }
}

dependencies {
    debugImplementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1")
    implementation(project(":shared:scheduler"))
    val bom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(bom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.fragment:fragment-ktx:1.9.1")
    implementation("androidx.biometric:biometric:1.4.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.glance:glance-appwidget:1.2.0")
    implementation("androidx.glance:glance-material3:1.2.0")
    implementation("androidx.health.connect:connect-client:1.1.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.82.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.82.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.glance:glance-appwidget-testing:1.2.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    androidTestImplementation(bom)
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.work:work-testing:2.12.0")
    androidTestImplementation("androidx.glance:glance-appwidget-testing:1.2.0")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Keep Gradle and bytecode on 17. Robolectric's API 37 framework needs a newer test JVM.
val testJdk = providers.environmentVariable("DAYLIGHT_TEST_JAVA_HOME")
    .orElse(providers.environmentVariable("JAVA_HOME_21_X64"))
    .orElse(providers.environmentVariable("JAVA_HOME_21_ARM64"))
    .orElse("/Applications/Android Studio.app/Contents/jbr/Contents/Home")
tasks.withType<Test>().configureEach {
    val java = file(testJdk.get()).resolve("bin/java")
    if (java.isFile) executable = java.absolutePath
    maxParallelForks = 1
    maxHeapSize = "1536m"
    systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
}
