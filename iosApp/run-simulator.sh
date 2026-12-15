#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
device="${DEVICE_ID:-$(xcrun simctl list devices available -j | python3 -c '
import json, sys
phones = [d for devices in json.load(sys.stdin)["devices"].values() for d in devices if d["name"].startswith("iPhone")]
if not phones: sys.exit("Install an iPhone simulator runtime in Xcode first.")
print(min(phones, key=lambda d: (d["state"] != "Booted", "Duo" not in d["name"]))["udid"])')}"
derived="${DAYLIGHT_DERIVED_DATA:-$PWD/build/DerivedData}"
xcrun simctl bootstatus "$device" -b
xcodebuild -project iosApp/Daylight.xcodeproj -scheme Daylight -configuration Debug \
  -destination "platform=iOS Simulator,id=$device" -derivedDataPath "$derived" build
app="$derived/Build/Products/Debug-iphonesimulator/Daylight.app"
bundle=$(/usr/libexec/PlistBuddy -c "Print :CFBundleIdentifier" "$app/Info.plist")
xcrun simctl install "$device" "$app"
xcrun simctl launch --terminate-running-process "$device" "$bundle"
