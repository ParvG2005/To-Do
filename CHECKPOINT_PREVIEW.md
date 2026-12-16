# Qwen3 1.7B · Session 1 preview

Use the latest installed iOS simulator and Android emulator. These builds use separate application IDs and the no-charge local Pro preview. Keep all artifacts, worlds and prompt lists outside Git. A device needs a temporary private copy during inference. Remove the preview apps after use.

## Android

Build the debug app and its instrumentation APK with `./gradlew :androidApp:assembleDebug :androidApp:assembleDebugAndroidTest`. Install both, then use `adb shell run-as com.parvg.daylight.ckpt17` to stage the following under the debug app’s `files/` directory.

- `model.litertlm` is the 4-bit CPU bundle with stop token 151645 and no extra start token.
- `tokenizer.json` is the matching Qwen3 tokenizer.
- `<persona>-public.daylight` is the public backup. Omit it for the empty profile.
- `<persona>-prompts.json` is an array of requests for the automated preview.

To seed the standalone app once, stage the graduate-student archive and a `seed-once` marker before launch. The test uses its own store. Run one persona at a time.

```sh
adb shell am instrument -w -e persona grad-student \
  -e class com.parvg.daylight.CheckpointPreviewTest \
  com.parvg.daylight.ckpt17.test/androidx.test.runner.AndroidJUnitRunner
```

## iOS simulator

Use the CPU-only llama.cpp fallback for simulator testing. With the official b13385 source in an external `$LLAMA` directory, prepare the module and static libraries outside the checkout. Choose an external `$OUT` path without spaces and an iPhone simulator `$UDID`.

```sh
mkdir -p "$OUT/include"
cp "$LLAMA/include/llama.h" "$LLAMA/ggml/include/"*.h "$OUT/include/"
echo 'module CheckpointLlama [system] { header "llama.h" export * }' > "$OUT/include/module.modulemap"
cmake -S "$LLAMA" -B "$OUT/build" -G Ninja -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_SYSTEM_NAME=iOS -DCMAKE_OSX_SYSROOT="$(xcrun --sdk iphonesimulator --show-sdk-path)" \
  -DCMAKE_OSX_ARCHITECTURES=arm64 -DCMAKE_OSX_DEPLOYMENT_TARGET=17.0 \
  -DCMAKE_TRY_COMPILE_TARGET_TYPE=STATIC_LIBRARY -DGGML_NATIVE=OFF -DGGML_METAL=OFF \
  -DGGML_ACCELERATE=ON -DGGML_OPENMP=OFF -DLLAMA_BUILD_COMMON=OFF \
  -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_TOOLS=OFF \
  -DLLAMA_BUILD_SERVER=OFF -DBUILD_SHARED_LIBS=OFF
cmake --build "$OUT/build" --target llama -j 4
xcodebuild -project iosApp/Daylight.xcodeproj -scheme Daylight -configuration Debug \
  -destination "platform=iOS Simulator,id=$UDID" -derivedDataPath "$OUT/DerivedData" \
  DAYLIGHT_ID=com.parvg.daylight.ckpt17 SWIFT_INCLUDE_PATHS="$OUT/include" \
  OTHER_SWIFT_FLAGS='$(inherited) -DCHECKPOINT_PREVIEW' \
  DAYLIGHT_CHECKPOINT_LDFLAGS="$(find "$OUT/build" -name '*.a' | tr '\n' ' ') -lc++ -framework Accelerate" build
xcrun simctl install "$UDID" "$OUT/DerivedData/Build/Products/Debug-iphonesimulator/Daylight.app"
```

Stage `model.gguf` and the same persona files in the app’s Documents directory. Use `xcrun simctl get_app_container "$UDID" com.parvg.daylight.ckpt17 data` to locate its container.

```sh
xcrun simctl launch --terminate-running-process --console "$UDID" com.parvg.daylight.ckpt17 \
  -ui-testing -daylight-checkpoint-demo -persona grad-student
```

## Reading the previews

Use `grad-student`, `college-student`, `bakery-owner`, `freelance-designer`, `working-parent`, `retiree` or `empty`. The demo submits each request independently, displays the proposed changes and cancels them. Preview completion verifies the connection. It cannot establish that the proposed action matches the request.

Both runtimes use the app’s v5 context, a 1,024-token window and a 192-token minimum response allowance. Time to first output on Android includes prompt construction and cold engine setup. The simulator timer starts after token counting and model loading. Android PSS and iOS resident memory measure different things.

## Mac-hosted preview

The optional server is a private local test tool. Both debug apps switch modes when a temporary file named \`preview-api.key\` is present beside the model path. Use a new random key per run and the same value on the Mac. Keep this key out of Git. Place it in the app container using the same private staging procedure as the weights. API mode needs no weight or vocabulary file on either device.

Bind the Mac service to \`127.0.0.1:18793\`. The iOS simulator can use Mac loopback. Forward the Android emulator with \`adb reverse --no-rebind tcp:18793 tcp:18793\`. No external service is required.

The two endpoints accept POST requests containing a JSON object with a single \`prompt\` string. This is the full rendered system and user prompt, including the public v5 context. Both clients send the temporary bearer key and the base64 SHA-256 of the UTF-8 prompt in \`X-Daylight-Prompt-SHA256\`.

- \`/count\` returns a JSON object with the integer field \`count\`.
- \`/generate\` streams newline-delimited JSON. Each event contains a text \`delta\`. End with a \`done\` field set to true. A response with \`error\` set to \`limit\` or \`failed\` ends the request without applying partial output.

Do not log the prompt or key. The app still checks the generated commands against the store. After testing, remove the private key files, stop the server and remove only this port forward with \`adb reverse --remove tcp:18793\`.
