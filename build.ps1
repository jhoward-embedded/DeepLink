# DeepLink build script (Windows PowerShell)
#
# Prerequisites:
#   - JDK 17, Android SDK + NDK (set ANDROID_NDK_HOME)
#   - rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
#   - cargo install cargo-ndk
#   - Gradle wrapper: included in the repo. If missing, run
#     `gradle wrapper --gradle-version 8.13` once, or open in Android Studio.

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path

# Auto-detect Android SDK / NDK if not set
if (-not $env:ANDROID_HOME) {
    $candidate = "$env:LOCALAPPDATA\Android\Sdk"
    if (Test-Path $candidate) { $env:ANDROID_HOME = $candidate }
}
if (-not $env:ANDROID_NDK_HOME -and $env:ANDROID_HOME) {
    $ndk = Get-ChildItem "$env:ANDROID_HOME\ndk" -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending | Select-Object -First 1
    if ($ndk) { $env:ANDROID_NDK_HOME = $ndk.FullName }
}
if (-not $env:ANDROID_HOME) { throw "Android SDK not found. Set ANDROID_HOME." }
if (-not $env:ANDROID_NDK_HOME) { throw "Android NDK not found. Set ANDROID_NDK_HOME." }
Write-Host "==> SDK: $env:ANDROID_HOME"
Write-Host "==> NDK: $env:ANDROID_NDK_HOME"

Push-Location "$root\rust"
try {
    Write-Host "==> Building Rust for Android..."
    cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -o ../app/src/main/jniLibs build --release

    Write-Host "==> Generating Kotlin bindings..."
    cargo run --bin uniffi-bindgen -- generate `
        --library target/aarch64-linux-android/release/libdeeplink_core.so `
        --language kotlin --out-dir bindings_out

    $dest = "$root\app\src\main\java\com\deeplink\automation"
    New-Item -ItemType Directory -Force $dest | Out-Null
    $kt = Get-ChildItem bindings_out -Filter *.kt -Recurse | Select-Object -First 1
    if (-not $kt) { throw "No Kotlin bindings generated" }

    $target = Join-Path $dest "deeplink_core.kt"
    (Get-Content $kt.FullName) -replace '^package .*$', 'package com.deeplink.automation' |
        Set-Content $target
    Write-Host "==> Bindings written to $target"
}
finally {
    Pop-Location
}

Push-Location $root
try {
    if (Test-Path .\gradlew.bat) {
        Write-Host "==> Building APK..."
        .\gradlew.bat assembleDebug
        Write-Host "==> APK: app\build\outputs\apk\debug\app-debug.apk"
    }
    else {
        Write-Host "No gradle wrapper found. Open the project in Android Studio,"
        Write-Host "or run: gradle wrapper --gradle-version 8.7"
    }
}
finally {
    Pop-Location
}