# сборка

[ [english](building.md) | русский ]

приложение состоит из двух частей: ядро прокси на rust (`src/`), которое
собирается в `libtgwsproxy.so`, и android-приложение на kotlin и jetpack
compose (`app/`). скрипты ниже — для windows.

## что понадобится

- android sdk с ndk (android studio → sdk manager → sdk tools → ndk).
  скрипты находят sdk через `ANDROID_SDK_ROOT`, `ANDROID_HOME` или `sdk.dir`
  в `local.properties`.
- rust с [rustup.rs](https://rustup.rs). цели под android
  (`aarch64-linux-android`, `armv7-linux-androideabi`) скрипт добавит сам.
- jdk 17 или новее в `JAVA_HOME`.

## ядро

```bat
build_so.bat
```

собирает ядро под arm64-v8a и armeabi-v7a и кладёт его в
`app/src/main/jniLibs`. перезапускай после любой правки в `src/`.

юнит-тесты ядра (разрезание tls и http) идут без android:

```bat
rustc --edition 2021 --test src/desync.rs -o desync-test.exe && desync-test.exe
```

## приложение

отладочная сборка под одну архитектуру:

```bat
gradlew :app:assembleArm64Debug
```

релизные apk под все архитектуры:

```bat
build_apk.bat
```

apk появятся в `app/release`. варианты: `universal` (android 5.0+), `arm64`
(android 7.0+) и `arm32` (android 5.0+).

## подпись

без ключа релизные сборки получаются неподписанными, и android их не
поставит. чтобы подписывать, допиши в `local.properties`:

```properties
KEYSTORE_FILE=../release.keystore
KEYSTORE_PASSWORD=...
KEY_ALIAS=...
KEY_PASSWORD=...
```

ключ и `local.properties` в репу не кидай. все релизы должны быть
подписаны одним и тем же ключом, иначе android не поставит обновление
поверх старой версии и обновление из приложения перестанет работать.

## скриншоты

скриншоты для readme делает тест на robolectric и roborazzi, без телефона
и эмулятора:

```bat
gradlew :app:testArm64DebugUnitTest --tests com.amurcanov.tgwsproxy.ScreensTest
```

они сохраняются в `docs/screenshots/en` и `docs/screenshots/ru`.

## релизы

см. [releasing-ru.md](releasing-ru.md).
