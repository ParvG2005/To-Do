import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("plugin.compose")
    id("io.github.takahirom.roborazzi") version "1.82.0"
}

val localProperties = Properties().apply {
    providers.fileContents(rootProject.layout.projectDirectory.file("local.properties")).asText.orNull
        ?.let { load(it.reader()) }
}
val assistantUrl: String = localProperties.getProperty("daylight.assistantUrl")?.trim()?.takeIf { it.isNotEmpty() }
    ?: "http://10.0.2.2:18793"
val assistantBetaKey: String = localProperties.getProperty("daylight.assistantBetaKey")?.trim()?.takeIf { it.isNotEmpty() }
    ?: localProperties.getProperty("daylight.assistantBetaKeyFile")?.trim()?.takeIf { it.isNotEmpty() }?.let {
        providers.fileContents(objects.fileProperty().fileValue(rootProject.file(it))).asText.orNull?.trim()
    }.orEmpty()
fun javaString(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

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
        // Hosted assistant. Values come from local.properties (git-ignored), never from the repo:
        //   daylight.assistantUrl=http://10.0.2.2:18793
        //   daylight.assistantBetaKey=<key>   or   daylight.assistantBetaKeyFile=/path/to/beta.key
        // Without a key the assistant stays on this device and Settings says the server is not configured.
        buildConfigField("String", "ASSISTANT_URL", javaString(assistantUrl))
        buildConfigField("String", "ASSISTANT_BETA_KEY", javaString(assistantBetaKey))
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
    // A long-lived daemon keeps the environment it started with: hand the snapshot switches to the test JVM.
    for (name in listOf("DAYLIGHT_SNAPSHOT_MATRIX", "DAYLIGHT_SNAPSHOT_PROFILE", "DAYLIGHT_SNAPSHOT_DIR"))
        providers.environmentVariable(name).orNull?.let { environment(name, it) }
}
