# Daylight

An offline mobile planner. The iOS app targets iOS 17 and later. The shared Kotlin libraries build for iOS, Android API 34+ and JVM tests.

## Run on an iPhone simulator

Use an Apple Silicon Mac with Xcode, an installed iOS runtime, Java 17 and the Android SDK platform 35. Xcode builds the Kotlin framework automatically. The first build downloads the Gradle, Kotlin Native and Swift test dependencies.

Open `iosApp/Daylight.xcodeproj` and run the shared **Daylight** scheme. For Claude Desktop’s iOS Simulator, select the same project and scheme. To install and launch on an existing simulator from Terminal, run `./iosApp/run-simulator.sh`. Set `DEVICE_ID` to a simulator UUID to select a specific device. This script does not erase simulator data.

The checked-in project is generated from `iosApp/project.yml`. Regenerate only after adding files or changing target settings with `xcodegen generate --spec iosApp/project.yml` (XcodeGen 2.49.1).

## Identifiers

The development bundle ID is `com.parvg.daylight`, the App Group is `group.com.parvg.daylight` and the reserved Android ID is `com.parvg.daylight`. The Apple team is intentionally unset. To sign for a device, create an untracked `iosApp/Local.xcconfig` with `DEVELOPMENT_TEAM`, `DAYLIGHT_ID` and `DAYLIGHT_GROUP` matching your registered identifiers and provisioning profile.

## Verification

- `./gradlew jvmTest iosSimulatorArm64Test :shared:scheduler:assembleDebug` runs the shared tests, including migration coverage, and builds the Android library.
- Use Product → Test on the Daylight scheme for Swift, snapshot and iOS interaction tests. Use a separate simulator for tests.
