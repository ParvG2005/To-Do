# Daylight

An offline mobile planner. The iOS app targets iOS 17 and later. The Android app targets API 37 and runs on Android 14 or later. Both apps use the shared Kotlin store, planner and reminder scheduler.

## Run on an iPhone simulator

Use an Apple Silicon Mac with Xcode, an installed iOS runtime, Java 17 and the Android SDK platform 37.2. Xcode builds the Kotlin framework automatically. The first build downloads the Gradle, Kotlin Native and Swift test dependencies.

Open `iosApp/Daylight.xcodeproj` and run the shared **Daylight** scheme. For Claude Desktop’s iOS Simulator, select the same project and scheme. To install and launch on an existing simulator from Terminal, run `./iosApp/run-simulator.sh`. Set `DEVICE_ID` to a simulator UUID to select a specific device. This script does not erase simulator data.

The checked-in project is generated from `iosApp/project.yml`. Regenerate only after adding files or changing target settings with `xcodegen generate --spec iosApp/project.yml` (XcodeGen 2.49.1).

## Run on Android

Install the Android 37.2 platform, Build Tools 37.0.0 and an API 34 or newer system image. Open the repository root in Android Studio and select the **androidApp** run configuration. The Gradle wrapper uses JDK 17. For Robolectric on API 37 set `DAYLIGHT_TEST_JAVA_HOME` to JDK 21 or newer. On macOS the project can also use Android Studio’s bundled JBR.

```sh
./gradlew :androidApp:assembleDebug :androidApp:assembleDebugAndroidTest
adb devices
export ANDROID_SERIAL=emulator-5554
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -W -n com.parvg.daylight/.MainActivity
```

Choose the emulator serial printed by adb. Use a dedicated emulator for instrumented tests because they create and remove test records. The app can operate offline. Android requests notification, alarm, speech and Health Connect access only when relevant.

For a locally signed test bundle, run `./gradlew :androidApp:bundleRelease -Pdaylight.testSigning=true`. This uses the Android debug certificate. Production builds use a separate upload key supplied through `DAYLIGHT_KEYSTORE`, `DAYLIGHT_STORE_PASSWORD`, `DAYLIGHT_KEY_ALIAS` and `DAYLIGHT_KEY_PASSWORD`. Keep these values outside source control.

## Identifiers

The development bundle ID is `com.parvg.daylight`, the App Group is `group.com.parvg.daylight` and the Android application ID is `com.parvg.daylight`. The Apple team is intentionally unset. To sign for a device, create an untracked `iosApp/Local.xcconfig` with `DEVELOPMENT_TEAM`, `DAYLIGHT_ID` and `DAYLIGHT_GROUP` matching your registered identifiers and provisioning profile.

The **DaylightWidgets** and **DaylightShare** extensions use the same App Group as the app. Their bundle IDs end in `.widgets` and `.share`. For a device build, register both extension identifiers and enable the shared group on all three targets.

## Backup and recovery

Open **Today → Settings → Export and restore**. Save a `.daylight` file to Files. The archive uses uncompressed ZIP entries and has a 128 MiB limit. Private items are excluded by default. Including them requires authentication, and the exported file itself is unencrypted. Store it somewhere secure.

Restore validates the archive before asking to replace the current library. It restores Trash, resets undo history, locks Private items and rebuilds reminders once notification access is available. Cancel before confirmation to keep the current library.

## Keyboard

Use ⌘N for capture, ⌘F for search, ⌘Return to finish the open task or selected tasks, ⌘Z and ⇧⌘Z to undo and redo, and ⌘1 through ⌘5 for Today, Inbox, Lists, Plan and Track.

## Verification

- `./gradlew jvmTest iosSimulatorArm64Test :androidApp:assembleDebug` runs the shared tests, including migration coverage, and builds the Android app.
- Use Product → Test on the Daylight scheme for Swift, snapshot and iOS interaction tests. Use a separate simulator for tests.
- Run Android host tests with `./gradlew :androidApp:testDebugUnitTest`. Run the visual regression suite with `DAYLIGHT_SNAPSHOT_MATRIX=1 ./gradlew :androidApp:verifyRoborazziDebug`. Review rendered changes before recording any new reference images.
- Install the Android test APK with `adb install -r androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk` and run `adb shell am instrument -w com.parvg.daylight.test/androidx.test.runner.AndroidJUnitRunner`.
- See [Android verification](androidApp/release/VERIFICATION.md) for the tested devices, release checks and remaining limitations.
