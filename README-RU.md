# TG WS Proxy Android

<img src="docs/icon.png" width="96" align="right" alt="Иконка TG WS Proxy">

[ [English](README.md) | Русский ]

TG WS Proxy — локальный MTProto-прокси для Telegram на Android. Он ведёт
трафик Telegram через WebSocket, напрямую к дата-центрам Telegram или через
Cloudflare, и сам находит, как обойти блокировки вашего провайдера, чтобы
фото, видео и голосовые грузились как обычно. Root не нужен, место под VPN
не занимает.

[![Release](https://img.shields.io/github/v/release/fucksynth/tg-ws-proxy-android?label=release)](https://github.com/fucksynth/tg-ws-proxy-android/releases/latest)
![Android](https://img.shields.io/badge/Android-5.0%2B-3DDC84?logo=android&logoColor=white)

Это форк [tg-ws-proxy-android](https://github.com/amurcanov/tg-ws-proxy-android)
от amurcanov, который, в свою очередь, перенесён с
[tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy) от Flowseal.

<p align="center">
  <img src="docs/screenshots/ru/connection.png" width="200" alt="Запуск">
  <img src="docs/screenshots/ru/settings.png" width="200" alt="Настройки">
  <img src="docs/screenshots/ru/logs.png" width="200" alt="Журнал">
  <img src="docs/screenshots/ru/info.png" width="200" alt="Информация">
</p>

## Как установить

Скачайте APK со страницы [Releases](https://github.com/fucksynth/tg-ws-proxy-android/releases/latest):

- `arm64` — почти для любого телефона последних лет;
- `universal` — если не уверены.

Вручную ставить нужно только один раз. Дальше приложение само проверяет
новые версии на GitHub, скачивает обновление и открывает системный
установщик — остаётся нажать «Установить». Проверку можно выключить в
Настройки → Приложение.

## Как начать

1. Откройте приложение и нажмите на круглую иконку. Появится уведомление,
   что прокси работает в фоне.
2. Нажмите «Применить в Telegram» и подтвердите прокси в своём клиенте.
   Подходит официальный Telegram, а также AyuGram, Plus Messenger, NekoGram
   и похожие.
3. Если фото или голосовые зависают, заведите свой Cloudflare Worker
   (см. [docs/dpi-ru.md](docs/dpi-ru.md)) и дайте приложению подобрать способ
   обхода.

## Что внутри

- **Свой Cloudflare Worker.** Можно указать один воркер или несколько. Код
  воркера копируется прямо из приложения, инструкция там же. Воркер пускает
  только к серверам Telegram, так что чужие им как открытым прокси не
  воспользуются.
- **Обход блокировок.** Там, где DPI провайдера режет Cloudflare, приложение
  по очереди пробует способы подключения: разрез ClientHello, TLS-записи,
  SNI в разном регистре, другие порты Cloudflare, чистые IP Cloudflare,
  обычный HTTP. Рабочий способ запоминается отдельно
  для Wi-Fi, мобильной сети и VPN, а если перестаёт работать — подбирается
  заново. Подробно — в [docs/dpi-ru.md](docs/dpi-ru.md).
- **Проверка объёмом.** Некоторые провайдеры пропускают рукопожатие, а потом
  замораживают соединение после первых 16–20 КБ. Поэтому и способы, и сам
  воркер проверяются настоящим трафиком, а не только рукопожатием. Кнопки
  «Проверить воркер» и «Проверить все способы» в настройках показывают, что
  работает в вашей сети прямо сейчас.
- **Отправить логи.** Одно нажатие собирает в zip полный журнал, результаты
  всех проверок, настройки и сведения о телефоне (адреса воркеров, свой домен и ключ
  скрыты) и
  открывает обычное меню «Поделиться»: Google Диск, почта, любой мессенджер.
- **Обновления с GitHub** прямо в приложении.
- **Material 3.** Светлая и тёмная темы, Dynamic Colors на Android 12+ и
  встроенные палитры для старых телефонов. Русский и английский.

## Как это работает

```text
Telegram → локальный MTProto-прокси (127.0.0.1:1443) → WebSocket по TLS → DC Telegram
                                                        └ или через Cloudflare / свой воркер
```

Ядро прокси написано на Rust. Оно берёт номер DC из первого пакета,
открывает WebSocket-соединение к этому дата-центру (напрямую или через
Cloudflare) и держит пул готовых соединений, чтобы чаты открывались без
задержки.

## Что-то не работает

Нажмите «Отправить логи» (во вкладке «Информация» или в журнале) и
приложите zip к [issue](https://github.com/fucksynth/tg-ws-proxy-android/issues).
Напишите, какой у вас провайдер и что именно зависает.

## Поддержать

Если приложение помогает, разработку можно поддержать на
[DonatePay](https://new.donatepay.ru/donate/fucksynth).

## Сборка

См. [docs/building-ru.md](docs/building-ru.md).

## Лицензия

GPL-3.0, см. [LICENSE](LICENSE). Оригинальный tg-ws-proxy от Flowseal
распространяется под лицензией MIT.

## Спасибо

- [amurcanov](https://github.com/amurcanov) — за Android-приложение, на
  котором основан форк
- [Flowseal](https://github.com/Flowseal) — за tg-ws-proxy и воркер
- Всем в обсуждениях tg-ws-proxy, кто проверял способы обхода на своих
  провайдерах
