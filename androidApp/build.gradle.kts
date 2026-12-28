import java.security.MessageDigest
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
// Daylight Local (variant B) runs the Flash model on the phone with llama.cpp. Both inputs live outside the repo and
// are named in local.properties (git-ignored), never committed:
//   daylight.llamaAndroid=/path/to/native-llama/out/android   (prebuilt b13385: jniLibs/<abi>/*.so and include/)
//   daylight.localModel=/path/to/flash-q8_0-4993.gguf          (release builds pin its size and SHA-256; the file
//                                                               itself is shared with testers apart from the APK)
fun localPath(key: String, what: String): File {
    val value = localProperties.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw GradleException("Daylight Local needs $key in local.properties: $what")
    return file(value).also { if (!it.exists()) throw GradleException("$key in local.properties points at $it, which does not exist ($what)") }
}
// GitHub has neither input. DAYLIGHT_WITHOUT_NATIVE=true compiles and tests everything else there; that app cannot run
// the model, so it is only ever signed with the debug key and never becomes a tester build.
val withoutNative = providers.environmentVariable("DAYLIGHT_WITHOUT_NATIVE").orNull == "true"
val llamaAndroid: File? = if (withoutNative) null
    else localPath("daylight.llamaAndroid", "the prebuilt llama.cpp Android output with jniLibs/ and include/")
if (llamaAndroid != null && (!llamaAndroid.resolve("include/llama.h").isFile || !llamaAndroid.resolve("jniLibs/arm64-v8a/libllama.so").isFile))
    throw GradleException("daylight.llamaAndroid ($llamaAndroid) must contain include/llama.h and jniLibs/arm64-v8a/libllama.so")

/** SHA-256 of [file], hex. Release builds pin it so the app can tell the tester they picked the right model file. */
fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered(8 shl 20).use { input ->
        val buffer = ByteArray(8 shl 20)
        while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

android {
    namespace = "com.parvg.daylight"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        // Installs beside the hosted variant (A, com.parvg.daylight).
        applicationId = "com.parvg.daylight.local"
        minSdk = 34
        targetSdk = 37
        versionCode = 3
        versionName = "1.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Testers get the assistant without the Pro demo: it is what this build is for.
        buildConfigField("boolean", "ASSISTANT_FOR_TESTERS", "true")
        // The model testers choose in the app. Empty in debug builds (any GGUF is accepted there); release builds fill
        // these from daylight.localModel below.
        buildConfigField("String", "MODEL_NAME", "\"\"")
        buildConfigField("long", "MODEL_SIZE", "0L")
        buildConfigField("String", "MODEL_SHA256", "\"\"")
        ndk { abiFilters += "arm64-v8a" }
        if (llamaAndroid != null) externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared", "-DLLAMA_ANDROID=${llamaAndroid.absolutePath}")
            }
        }
    }
    ndkVersion = "27.1.12297006"
    if (llamaAndroid != null) externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    // The prebuilt llama.cpp libraries are packed from outside the repo.
    if (llamaAndroid != null) sourceSets["main"].jniLibs.directories += llamaAndroid.resolve("jniLibs").absolutePath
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
            signingConfig = if (withoutNative || providers.gradleProperty("daylight.testSigning").orNull == "true")
                signingConfigs.getByName("debug") else signingConfigs.findByName("upload")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    packaging {
        resources.excludes += setOf("META-INF/LICENSE.md","META-INF/LICENSE-notice.md")
        // ggml finds its CPU backend by scanning nativeLibraryDir, so the .so files must be extracted on install.
        jniLibs.useLegacyPackaging = true
        jniLibs.pickFirsts += "**/libc++_shared.so"
    }
}

// The model is not in the APK (it would make it 2.2 GB and every update need that much free space again). Testers get
// the GGUF as a separate file and choose it in the assistant; release builds pin its name, size and SHA-256.
androidComponents {
    if (!withoutNative) onVariants(selector().withBuildType("release")) { variant ->
        val model = provider { localPath("daylight.localModel", "the Flash GGUF testers are given with release builds") }
        val fields = variant.buildConfigFields ?: return@onVariants
        fields.put("MODEL_NAME", model.map { com.android.build.api.variant.BuildConfigField("String", "\"${it.name}\"", null) })
        fields.put("MODEL_SIZE", model.map { com.android.build.api.variant.BuildConfigField("long", "${it.length()}L", null) })
        fields.put("MODEL_SHA256", model.map { com.android.build.api.variant.BuildConfigField("String", "\"${sha256(it)}\"", null) })
    }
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
