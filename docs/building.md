# building

[ english | [русский](building-ru.md) ]

the app has two parts: the proxy core in rust (`src/`), built into
`libtgwsproxy.so`, and the android app in kotlin and jetpack compose (`app/`).
the scripts below are for windows.

## what you need

- android sdk with the ndk (android studio → sdk manager → sdk tools → ndk).
  the scripts find the sdk through `ANDROID_SDK_ROOT`, `ANDROID_HOME` or
  `sdk.dir` in `local.properties`.
- rust from [rustup.rs](https://rustup.rs). the android targets
  (`aarch64-linux-android`, `armv7-linux-androideabi`) are added by the script.
- jdk 17 or newer in `JAVA_HOME`.

## the core

```bat
build_so.bat
```

it builds the core for arm64-v8a and armeabi-v7a and puts it into
`app/src/main/jniLibs`. rerun it after any change in `src/`.

the core's unit tests (tls and http splitting) run without android:

```bat
rustc --edition 2021 --test src/desync.rs -o desync-test.exe && desync-test.exe
```

## the app

a debug build for one abi:

```bat
gradlew :app:assembleArm64Debug
```

release apks for all abis:

```bat
build_apk.bat
```

the apks go to `app/release`. flavors: `universal` (android 5.0+), `arm64`
(android 7.0+) and `arm32` (android 5.0+).

## signing

without a key, release builds come out unsigned and android won't install
them. to sign them, add to `local.properties`:

```properties
KEYSTORE_FILE=../release.keystore
KEYSTORE_PASSWORD=...
KEY_ALIAS=...
KEY_PASSWORD=...
```

don't ever commit the key or `local.properties`. every release must be signed
with the same key, otherwise android won't install the update over the old
version and in-app updates stop working.

## screenshots

the screenshots in the readme are made by a test on robolectric and
roborazzi, without a phone or emulator:

```bat
gradlew :app:testArm64DebugUnitTest --tests com.amurcanov.tgwsproxy.ScreensTest
```

they are written to `docs/screenshots/en` and `docs/screenshots/ru`.

## releases

see [releasing.md](releasing.md).
