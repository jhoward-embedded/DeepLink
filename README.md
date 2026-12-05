# DeepLink

Android APK that automates Bing searches in the real browser (Chrome / Bing app)
using an **AccessibilityService**, with a **Rust core** deciding typing rhythm
and delays.

```
Kotlin: AutoSearchService (AccessibilityService)  ← finds field, types, submits
        │ JNI (uniffi)
Rust:   deeplink_core (.so)                       ← state machine, randomized delays
```

## How it works

No view IDs needed. The service draws a floating overlay: a **draggable dot** and a
**START/STOP button**.

1. You drag the dot onto the browser's search bar (Chrome omnibox or Bing app).
2. Press START. The service taps the dot's location (making the dot briefly
   touch-transparent so the tap reaches the app), then grabs the focused input node.
3. The Rust `Engine` returns one `Step` at a time:
   `TypeChar { prefix, delay_ms }`, `Submit`, `WaitForResults`, `Wait`, `Done`.
4. Kotlin executes each step:
   - types by calling `ACTION_SET_TEXT` with a growing prefix (character by character,
     with a small extra pause after spaces),
   - submits with `ACTION_IME_ENTER` (API 30+) or by clicking a Search/Go button,
   - waits for content changes to settle, then waits a randomized delay before the
     next query (re-tapping the dot to focus the field again).
5. Press STOP on the floating button to abort.

## Prerequisites

- JDK 17, Android SDK, Android NDK (`ANDROID_NDK_HOME` set)
- Rust with Android targets:
  ```
  rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
  cargo install cargo-ndk
  ```
- Gradle wrapper is included; if it's missing, run `gradle wrapper --gradle-version 8.13`
  once, or just open the project in Android Studio.

## Build

```powershell
.\build.ps1
```

Or manually:

```powershell
cd rust
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -o ../app/src/main/jniLibs build --release
cargo run --bin uniffi-bindgen -- generate --library target/aarch64-linux-android/release/libdeeplink_core.so --language kotlin --out-dir bindings_out
# move bindings_out/uniffi/deeplink_core/deeplink_core.kt to
# app/src/main/java/com/deeplink/automation/deeplink_core.kt
# and change its `package` line to `package com.deeplink.automation`
cd ..
gradlew assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`

## Usage

1. Install the APK (sideload — Play Store does not allow accessibility-based automation).
2. Open the app → **Enable DeepLink in Accessibility settings** (toggle it on manually).
3. Enter queries (one per line) — or set a count and press **Generate** to fill the list
   with that many auto-generated phrases — then set typing delay (per character) and
   delay between searches.
4. Press **Show floating controls**. A dot and a START/STOP button appear.
5. Open Chrome (Bing as default engine) or the Bing app, **drag the dot onto the search
   bar**, keep the screen on and unlocked, then press **START** on the floating button.
6. The floating button shows progress as `33% (1/3)` plus a fill bar. When all
   queries finish, DeepLink returns to the foreground automatically.
7. Press **STOP** to abort. **Hide floating controls** removes the overlay.

The dot position is remembered, so you only place it once.

## Notes

- If the tap doesn't focus the field, try nudging the dot so its center sits exactly on
  the search box.
- Chrome web content (m.bing.com) is exposed to accessibility services, but the omnibox
  route is more reliable.

## Caveats

- The service must be enabled manually; Android has no programmatic way to do it.
- `ACTION_SET_TEXT` replaces the whole field value each step — it looks like typing and
  fires input events, but a few controlled inputs may fight it.
- Bing may show CAPTCHAs / flag automated patterns. Randomized delays help; nothing
  guarantees it. Automated searches also violate Microsoft's terms (and Microsoft
  Rewards rules) — use at your own risk, ideally not on accounts you care about.
- The screen must stay on and unlocked while running.
