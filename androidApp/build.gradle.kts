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
//   daylight.localModel=/path/to/flash-q8_0-4993.gguf          (bundled into release builds only)
fun localPath(key: String, what: String): File {
    val value = localProperties.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw GradleException("Daylight Local needs $key in local.properties: $what")
    return file(value).also { if (!it.exists()) throw GradleException("$key in local.properties points at $it, which does not exist ($what)") }
}
val llamaAndroid: File = localPath("daylight.llamaAndroid", "the prebuilt llama.cpp Android output with jniLibs/ and include/")
if (!llamaAndroid.resolve("include/llama.h").isFile || !llamaAndroid.resolve("jniLibs/arm64-v8a/libllama.so").isFile)
    throw GradleException("daylight.llamaAndroid ($llamaAndroid) must contain include/llama.h and jniLibs/arm64-v8a/libllama.so")

/**
 * Splits the model into uncompressed asset parts of at most [partSize] bytes (one asset can't exceed 2 GiB, and
 * the model is larger) and writes model/flash.manifest with each part, the total size and the SHA-256 the app
 * checks after joining them on the phone.
 */
abstract class SplitModel : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val model: RegularFileProperty
    @get:Input abstract val partSize: Property<Long>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun split() {
        val source = model.get().asFile
        val out = outputDir.get().asFile.resolve("model")
        outputDir.get().asFile.deleteRecursively()
        out.mkdirs()
        val digest = MessageDigest.getInstance("SHA-256")
        val parts = mutableListOf<String>()
        val buffer = ByteArray(8 shl 20)
        source.inputStream().buffered(buffer.size).use { input ->
            var index = 0
            var eof = false
            while (!eof) {
                val name = "model/flash-%02d.ggufpart".format(index)
                var written = 0L
                out.resolve(name.substringAfter('/')).outputStream().use { part ->
                    while (written < partSize.get()) {
                        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), partSize.get() - written).toInt())
                        if (n < 0) { eof = true; break }
                        part.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        written += n
                    }
                }
                if (written == 0L) out.resolve(name.substringAfter('/')).delete()
                else { parts += "$name:$written"; index++ }
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        out.resolve("flash.manifest").writeText(buildString {
            appendLine("name=${source.name}")
            appendLine("size=${source.length()}")
            appendLine("sha256=$sha")
            appendLine("parts=${parts.size}")
            parts.forEachIndexed { i, part -> appendLine("part.$i=$part") }
        })
        logger.lifecycle("Model ${source.name}: ${source.length()} bytes in ${parts.size} parts, sha256 $sha")
    }
}

android {
    namespace = "com.parvg.daylight"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        // Installs beside the hosted variant (A, com.parvg.daylight).
        applicationId = "com.parvg.daylight.local"
        minSdk = 34
        targetSdk = 37
        versionCode = 2
        versionName = "1.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Testers get the assistant without the Pro demo: it is what this build is for.
        buildConfigField("boolean", "ASSISTANT_FOR_TESTERS", "true")
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared", "-DLLAMA_ANDROID=${llamaAndroid.absolutePath}")
            }
        }
    }
    ndkVersion = "27.1.12297006"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    // The prebuilt llama.cpp libraries are packed from outside the repo.
    sourceSets["main"].jniLibs.directories += llamaAndroid.resolve("jniLibs").absolutePath
    // Model parts are stored, not deflated: the phone joins them with a plain read.
    androidResources { noCompress += "ggufpart" }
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
    packaging {
        resources.excludes += setOf("META-INF/LICENSE.md","META-INF/LICENSE-notice.md")
        // ggml finds its CPU backend by scanning nativeLibraryDir, so the .so files must be extracted on install.
        jniLibs.useLegacyPackaging = true
        jniLibs.pickFirsts += "**/libc++_shared.so"
    }
}

// Release builds carry the model; debug builds stay small (a model can be pushed for development, see LocalFlash).
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val split = tasks.register<SplitModel>("split${variant.name.replaceFirstChar { it.uppercase() }}Model") {
            model.fileProvider(provider { localPath("daylight.localModel", "the Flash GGUF bundled into release builds") })
            partSize.set(1L shl 29)  // 512 MiB, well under the 2 GiB asset limit
        }
        variant.sources.assets?.addGeneratedSourceDirectory(split, SplitModel::outputDir)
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
