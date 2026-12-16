# Android verification

Tested on 16 December 2026 using local, windowed Android Studio emulators. At most two Android emulators were active together during the UI checks. The iPhone 18 Pro simulator ran iOS 27.2 in Claude Desktop. The Android app uses the same Kotlin domain, store and scheduler as iOS.

## Build and release gates

- The development application ID is `com.parvg.daylight`. The app uses minSdk 34, targetSdk 37 and compileSdk 37.2, with AGP 9.5.3, Gradle 9.6.0 and Java 17. The Robolectric 37 tests run on a separate JVM, locally Android Studio’s JBR 25.
- The debug APK and test-signed release AAB passed signature and 16 KB alignment checks. The primary Pixel reported a 16,384-byte page size. Use `python3 tools/check_android.py` with both package paths.
- The database uses framework SQLite. AndroidX Graphics Path 1.1.0, brought in by Compose, ships `libandroidx.graphics.path.so` for four ABIs. Its initializer loads that library on Android. The packaging check allows only this dependency and validates every ELF load segment. This differs from the original zero-native-library assumption.
- A debug certificate signed the test bundle. Production signing, Play Console review and a public privacy policy remain release work. An offline policy is available in the app. The [Health Connect and Data safety draft](Health-and-data-safety.md) has no public URL configured.

## Test evidence

| Scope | Result |
| --- | --- |
| Shared logic | 58 JVM tests and 50 Kotlin iOS simulator tests passed. The schema check validated 45 undoable tools, 903 example calls and 228 held-out calls. |
| iOS 27.2 | 25 Swift tests, both font and snapshot checks, and seven UI tests passed. The iPad-only hardware keyboard test was skipped on iPhone. |
| Pixel 8, API 34 | 27 Android store, scheduling and migration tests passed against framework SQLite. All five tabs and pushed screens opened in light and dark. |
| Pixel 8 and Pixel 10 Pro XL | Each device passed 28 standard app checks. The additional Health Connect test needs isolated provider fixtures and was run separately on the primary Pixel. |
| Pixel Tablet, API 37 | Verified the centred 600 dp column in landscape. New List opened after fixing a nested scroll crash. All 12 focused navigation, editing, backup and settings retests passed. Three widget and health platform tests passed. |
| Pixel 9 Pro Fold, API 37 | Today, Lists, task detail and Plan Week retained their route in closed, half-open and open postures. Quick Capture kept a typed draft, the open sheet and keyboard through a full folding cycle. |
| Host checks | 19 host tests passed. Roborazzi verified 656 rendered images covering 41 screens or sheets, four display profiles, light and dark, and 100% and 200% font scale. |

The snapshot references come from the implementation and guard against regressions. They cover screen content and sheet windows. App navigation, system bars, the software keyboard and the persistent capture bar were inspected separately on emulators. A snapshot pass does not establish a pixel-for-pixel match with the Stitch mockups.

## Platform checks

- Capturing a title with a date and a duration placed the parsed chip and title above the Pixel keyboard. Back, drag-down and a scrim tap showed the discard confirmation. Keep editing preserved the text. Recreating the activity preserved a draft. Sharing text and a URL through Android opened a translucent capture sheet with the link in Notes. Discard returned to the originating screen.
- Back from Search returned to Lists, then Today. Fixed the previous navigation bug where different screens with the same route pattern could replace each other. A separate fix stopped pending notification explanations from stacking over another editor.
- Initial inexact scheduling, exact grant, permission revocation with process death, relaunch, package replacement, time-zone changes, force-stop and reboot were exercised on the primary AVD. A missed alarm appeared once after reboot. Replaying the boot event posted no duplicate. A separate SDK probe delivered an inexact idle alarm 13,522 ms late in one sample. This is an observation, not an upper bound.
- The WorkManager test driver advanced the refill job and restored a 59-item ledger to 60 with later coverage. Private notification actions and snoozes were checked for the appropriate authentication flags. No 24-hour unattended run was performed.
- Device tests exercised registered shortcuts, the tile launch intent, widget callbacks, tracker selection and archive handling, privacy filtering, and explicit light/dark colors in rendered Glance RemoteViews. These checks do not replace a complete launcher walkthrough or a midnight soak.
- A separate temporary Health Connect provider created hydration and sleep fixtures aged 5, 60 and 96 days. Without history access only day 5 imported. With access days 5 and 60 imported. Repeating the import added no duplicates. The provider excluded Daylight’s own write from imports. The fixture package and test samples were removed.
- Export and restore through DocumentsUI preserved a test task. The local Android backup transport restored the database with a successful result and rebuilt one pending reminder on first launch. The original backup transport and setting were restored.
- On the Pixel 8, cancelling the biometric prompt kept the draft. The test PIN and an emulated fingerprint unlocked the test list. Home relocked it, and the secure window blocked capture. Face authentication needs physical hardware.
- The first microphone tap requested audio permission. Denial kept typing available. The audio-disabled emulator did not establish successful offline voice recognition.

## Performance

AndroidX Macrobenchmark ran in a separate test package on the API 37 Pixel 10 Pro XL emulator. It used 10,000 tasks, 200 active weekly series with alerts and 1,826 daily water entries. Times are milliseconds with compilation disabled. Each screen measurement includes the applicable plan query and the first populated draw. Reminder reconciliation includes the OS alarm calls. Emulator results are indicative.

| Check | Run 1 | Run 2 | Run 3 | Median | Target |
| --- | ---: | ---: | ---: | ---: | ---: |
| Cold launch | 561.49 | 523.37 | 542.16 | 542.16 | < 1,000 |
| Today | 146.23 | 76.97 | 53.90 | 76.97 | < 100 |
| Week | 104.58 | 51.88 | 49.39 | 51.88 | < 100 |
| Month | 83.51 | 53.93 | 45.38 | 53.93 | < 150 |
| Custom, 92 days | 66.01 | 59.34 | 46.22 | 59.34 | < 150 |
| Track | 22.78 | 13.85 | 8.43 | 13.85 | < 100 |
| Tracker detail | 25.62 | 19.99 | 18.29 | 19.99 | < 100 |
| Full alarm reconciliation | 183.25 | 193.41 | 178.59 | 183.25 | < 200 |

All eight medians met the targets. The first Today and Week measurements exceeded them. The initial Custom median was 687.1 ms. The new calendar composes visible rows on demand and reuses decoded records until an edit invalidates them. The scheduler limits expansion of simple weekly reminders once it can prove the queue and its first overflow are covered. Missed-alert replay still uses the full calculation.

To repeat, use a dedicated primary AVD and run `./gradlew :androidBenchmark:connectedBenchmarkAndroidTest` with `ANDROID_SERIAL` set. The test uses `com.parvg.daylight.benchmark` for synthetic records and suppresses only the emulator warning.

## Reproduction

Run the build commands in the [project README](../../README.md). For the store and migration suite, select the API 34 AVD with `ANDROID_SERIAL` and run `./gradlew :shared:store:connectedAndroidDeviceTest`. The opt-in Health Connect test documents the additional fixture arguments in `HealthProviderIntegrationTest.kt`. Use emulator-only synthetic data. Never run fixture setup against an existing personal library.

## Follow-up end-to-end pass (16 December 2026)

A second pass on the API 37 Pixel 10 Pro XL and the API 34 Pixel 8 found and fixed these issues:

- An alert that fired while Daylight was open showed only a five-second in-app strip, with no sound and nothing in the shade. Foreground alerts now always post the system notification, quietly when in-app banners are off. Verified live: a 05:30 deadline alert arrived 43 ms late with Complete and both Snooze actions, and Snooze 10 min cleared it and queued the snooze.
- The ledger row was deleted before the notification was posted, so a process death in between could lose an alert. Posting now happens first. Expired snoozes stay for 24 hours so catch-up can replay them, and a Ready to start alert can no longer post twice when acknowledgement fails.
- Rejected notification actions now always clear the notification. Private notifications show “Daylight reminder” on the lock screen.
- Quick capture showed the raw matched phrase as one chip. It now shows separate date, work block, repeat and alert chips, as on iOS, and each removes only its own part.
- The Today header now reads “3h 40m planned · 1 due”, matching iOS and Plan › Day.
- Health Connect imports apply the 30- or 90-day window only on the first import, and the rationale lists the types used by linked trackers. BiometricPrompt survives rotation and folding. FLAG_SECURE applies only while Private content can be visible. `.daylight` files open from apps that send `application/zip` or `application/octet-stream`. The Capture widget's mic opens dictation.
- The first shortcut fix used a string resource for `targetPackage`. Android does not resolve resources there, and `publishedShortcutsReachTheRegisteredActivity` caught it. The benchmark build now uses its own shortcut XML.

Results after the fixes: shared JVM, iOS simulator and Android host tests passed, as did the Xcode suite (one iPad-only test skipped). Store and migration device tests passed 27 of 27 on the Pixel 8. The app device suite passed on both the Pixel 8 and the Pixel 10 Pro XL (29 tests, one skipped). Roborazzi references were re-recorded only for Today and the sheets drawn over it, after reviewing the diffs.

Still open: Android allows an inexact alarm up to a one-hour window, while the copy says “a few minutes late”. The 24-hour refill soak, the widget midnight soak and lowering the Urgent channel have not been run. The public privacy policy URL is still empty.

## Full Phase 0–6 pass on both platforms (16 December 2026)

Every phase's features were driven on the API 37 Pixel 10 Pro XL, the Pixel 9 Pro Fold AVD (closed, half-open and open) and the iPhone 18 Pro simulator, with an iPad Air for the readable column. Fixes from this pass:

- Android: a double-tapped back arrow could pop Today, the start destination. After that the Today tab did nothing and Back from a tab left the app. Back now never pops the start destination, and Today navigates back to it if needed.
- Both: while locked, Private timed deadlines were drawn as "Private · time" pins on Today and Plan. DESIGN allows only untitled work-block segments, so locked deadlines now count only in Month density.
- Android: hardware Enter in Quick capture submits, like the IME Done key. A screen lock set while Daylight is paused enables Private on resume. Widgets that follow the system theme switch light or dark without an app update. Timeline hour labels stay on one line at large font sizes.
- iOS: the tracker form gains Apple Health read and write controls, as on Android. Completing a repeating task from Task detail completes its next occurrence. Task detail shows "Paused" and readable Next dates. Edge-swipe back works on pushed screens. Back labels follow the screen underneath. Coverage reads "N of 60 used · 4 kept free". Restore copy depends on notification permission.
- Copy on both: "1 private task", "1 glass", "1 item", "1 result in 1 list", "Every month · day 1", "Template applied".

Still open:
- The iOS app has no AppIcon asset catalog. The project is generated by XcodeGen, which is not installed here.
- Android: FLAG_SECURE covers every screen while Private is unlocked, not just Private screens. This is deliberate, because unlocked Private tasks appear on Today and Plan too.
- Android: a warm `daylight://` link does not navigate while Quick capture is open.
- Not verified on emulators: fingerprint enrolment, real speech, Health Connect import, the reboot rebuild and the predictive-back animation.
