# Building

[ English | [Русский](building-ru.md) ]

The app has two parts: the proxy core in Rust (`src/`), built into
`libtgwsproxy.so`, and the Android app in Kotlin and Jetpack Compose (`app/`).
The scripts below are for Windows.

## What you need

- Android SDK with the NDK (Android Studio → SDK Manager → SDK Tools → NDK).
  The scripts find the SDK through `ANDROID_SDK_ROOT`, `ANDROID_HOME` or
  `sdk.dir` in `local.properties`.
- Rust from [rustup.rs](https://rustup.rs). The Android targets
  (`aarch64-linux-android`, `armv7-linux-androideabi`) are added by the script.
- JDK 17 or newer in `JAVA_HOME`.

## The core

```bat
build_so.bat
```

It builds the core for arm64-v8a and armeabi-v7a and puts it into
`app/src/main/jniLibs`. Run it again after any change in `src/`.

The core's unit tests (TLS and HTTP splitting) run without Android:

```bat
rustc --edition 2021 --test src/desync.rs -o desync-test.exe && desync-test.exe
```

## The app

A debug build for one ABI:

```bat
gradlew :app:assembleArm64Debug
```

Release APKs for all ABIs:

```bat
build_apk.bat
```

The APKs go to `app/release`. Flavors: `universal` (Android 5.0+), `arm64`
(Android 7.0+) and `arm32` (Android 5.0+).

## Signing

Without a key, release builds come out unsigned and Android won't install
them. To sign them, add to `local.properties`:

```properties
KEYSTORE_FILE=../release.keystore
KEYSTORE_PASSWORD=...
KEY_ALIAS=...
KEY_PASSWORD=...
```

Never commit the key or `local.properties`. Every release must be signed
with the same key, otherwise Android won't install the update over the old
version and in-app updates stop working.

## Screenshots

The screenshots in the README are made by a test on Robolectric and
Roborazzi, without a phone or emulator:

```bat
gradlew :app:testArm64DebugUnitTest --tests com.amurcanov.tgwsproxy.ScreensTest
```

They are written to `docs/screenshots/en` and `docs/screenshots/ru`.

## Releases

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Build and sign the APKs.
3. Create a release with the tag `vX.Y.Z` and attach the APKs. Keep `arm64`,
   `armv7` or `universal` in the file names: the app picks the file for the
   phone by these words.
