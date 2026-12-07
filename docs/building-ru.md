# Сборка

[ [English](building.md) | Русский ]

Приложение состоит из двух частей: ядро прокси на Rust (`src/`), которое
собирается в `libtgwsproxy.so`, и Android-приложение на Kotlin и Jetpack
Compose (`app/`). Скрипты ниже — для Windows.

## Что понадобится

- Android SDK с NDK (Android Studio → SDK Manager → SDK Tools → NDK).
  Скрипты находят SDK через `ANDROID_SDK_ROOT`, `ANDROID_HOME` или `sdk.dir`
  в `local.properties`.
- Rust с [rustup.rs](https://rustup.rs). Цели под Android
  (`aarch64-linux-android`, `armv7-linux-androideabi`) скрипт добавит сам.
- JDK 17 или новее в `JAVA_HOME`.

## Ядро

```bat
build_so.bat
```

Собирает ядро под arm64-v8a и armeabi-v7a и кладёт его в
`app/src/main/jniLibs`. Запускайте заново после любой правки в `src/`.

Юнит-тесты ядра (разрезание TLS и HTTP) идут без Android:

```bat
rustc --edition 2021 --test src/desync.rs -o desync-test.exe && desync-test.exe
```

## Приложение

Отладочная сборка под одну архитектуру:

```bat
gradlew :app:assembleArm64Debug
```

Релизные APK под все архитектуры:

```bat
build_apk.bat
```

APK появятся в `app/release`. Варианты: `universal` (Android 5.0+), `arm64`
(Android 7.0+) и `arm32` (Android 5.0+).

## Подпись

Без ключа релизные сборки получаются неподписанными, и Android их не
поставит. Чтобы подписывать, допишите в `local.properties`:

```properties
KEYSTORE_FILE=../release.keystore
KEYSTORE_PASSWORD=...
KEY_ALIAS=...
KEY_PASSWORD=...
```

Ключ и `local.properties` в репозиторий не кладите. Все релизы должны быть
подписаны одним и тем же ключом, иначе Android не поставит обновление
поверх старой версии и обновление из приложения перестанет работать.

## Скриншоты

Скриншоты для README делает тест на Robolectric и Roborazzi, без телефона
и эмулятора:

```bat
gradlew :app:testArm64DebugUnitTest --tests com.amurcanov.tgwsproxy.ScreensTest
```

Они сохраняются в `docs/screenshots/en` и `docs/screenshots/ru`.

## Релизы

1. Поднимите `versionCode` и `versionName` в `app/build.gradle.kts`.
2. Соберите и подпишите APK.
3. Создайте релиз с тегом `vX.Y.Z` и приложите APK. В именах файлов
   оставляйте `arm64`, `armv7` или `universal`: по этим словам приложение
   выбирает файл под телефон.
