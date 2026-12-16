# Zephyr Browser

<div align="center">

[![GitHub release](https://img.shields.io/github/v/release/project0day/Zephyrbrowser)](https://github.com/project0day/Zephyrbrowser/releases)
[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue)](./LICENSE)
[![Android](https://img.shields.io/badge/Android-7.0%2B-%233DDC84)](https://www.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.5-%237F52FF)](https://kotlinlang.org)
[![Build](https://github.com/project0day/Zephyrbrowser/actions/workflows/build.yml/badge.svg)](https://github.com/project0day/Zephyrbrowser/actions/workflows/build.yml)

**A privacy-focused Android browser written in Kotlin on top of the System WebView.**
No proprietary engine, no telemetry, no ads — a built-in ad blocker, VPN and AI assistant instead.

**[Download the latest APK](https://github.com/project0day/Zephyrbrowser/releases)**

</div>

---

## Screenshots

<p align="center">
<img src="screenshots/1.jpg" width="200" alt="Zephyr Browser screenshot 1">
<img src="screenshots/2.jpg" width="200" alt="Zephyr Browser screenshot 2">
<img src="screenshots/3.jpg" width="200" alt="Zephyr Browser screenshot 3">
<img src="screenshots/4.jpg" width="200" alt="Zephyr Browser screenshot 4">
<img src="screenshots/5.jpg" width="200" alt="Zephyr Browser screenshot 5">
<img src="screenshots/6.jpg" width="200" alt="Zephyr Browser screenshot 6">
<img src="screenshots/7.jpg" width="200" alt="Zephyr Browser screenshot 7">
<img src="screenshots/8.jpg" width="200" alt="Zephyr Browser screenshot 8">
</p>

## Features

| Area | Highlights |
|---|---|
| **Privacy** | Incognito tabs, ad and tracker blocking (EasyList-compatible engine, auto-updating lists), cookie-banner handling, per-site JavaScript / cookies / images / pop-ups / desktop mode, one-tap site data cleanup |
| **VPN** | WireGuard and AmneziaWG profiles: import several `.conf` files or a `.zip` at once, server ping, whole-phone or browser-only mode, kill switch, per-app exclusions, connection map, home-screen widget |
| **Home screen** | Greeting with weather, «Continue» card for the page you just left, customizable tools grid (1–10 per row, round or square), Recent and Bookmarks rows with large previews, custom wallpaper (kept in private tabs) |
| **Toolbar** | Fully customizable bar: choose and order the buttons, search at the top or at the bottom |
| **Tabs** | Tab switcher with previews, tab sleep for background tabs, crash recovery, floating video player |
| **Search** | Google, Yandex, DuckDuckGo, Bing, Brave, Startpage, Ecosia or a custom engine; live suggestions; image search |
| **AI assistant** | Built-in chat panel that can read and act on the current page; configurable models |
| **Downloads & files** | Own download manager with notifications, video saving, built-in file manager, photo / video / PDF viewers |
| **Reading** | Reader mode with text-to-speech, page translation, save pages offline, save as PDF |
| **Bookmarks & history** | Folders, HTML import / export, fast paged history with search; Back returns to the list a page was opened from |
| **Links from other apps** | Mini browser window (Custom Tabs) with translation, find in page, desktop mode, «Open in Zephyr» |
| **Passwords & autofill** | Encrypted password vault (AES-256-GCM, Android Keystore), CSV import / export, form autofill |
| **Tools** | QR scanner, offline voice input (Vosk — no Google services needed), userscripts, reminders / tasks |
| **Theming** | Material 3, 18 color themes and a custom accent, light / dark, per-site dark or sepia appearance |
| **Languages** | English, Русский, Français, Deutsch, Español, Italiano — switchable inside the app |

## Requirements

- Android 7.0 (API 24) or newer
- arm64-v8a or armeabi-v7a device

## Building

You need **JDK 17+** and the **Android SDK** (Android Studio installs both).

```bash
git clone https://github.com/project0day/Zephyrbrowser.git
cd Zephyrbrowser
./gradlew assembleRelease
```

If Android Studio did not create it for you, add `local.properties` with the SDK path first:

```properties
sdk.dir=/path/to/android-sdk
```

The first build downloads Gradle and all dependencies. The APK appears in
`app/build/outputs/apk/release/`. Without a signing key it is **unsigned**.

### Signing your own build (optional)

Create `keystore/keystore.properties` next to your key:

```properties
storeFile=../keystore/my-release-key.jks
storePassword=your-store-password
keyAlias=my-key-alias
keyPassword=your-key-password
```

The release build picks it up automatically. The `keystore/` folder is ignored by git — never commit it.

## Tech stack

| | |
|---|---|
| Language | Kotlin 2.5 (plus the vendored Java AmneziaWG engine) |
| UI | Android Views + Material 3 components |
| Web engine | Android System WebView via `androidx.webkit` |
| Storage | Room (with KSP), DataStore |
| Build | Android Gradle Plugin 9.5 · Gradle wrapper included · R8 |
| SDK | minSdk 24 · targetSdk 34 · compileSdk 37 |
| Version | 1.9.25 (versionCode 150) |

## Project layout

```text
app/src/main/java/com/zephyr/browser/
├── MainActivity.kt     # browser window: omnibox, toolbar, tabs, menus
├── TabManager.kt       # tabs, WebView lifecycle, session restore
├── BrowserClient.kt    # request interception, ad blocking hooks
├── AdBlockEngine.kt    # EasyList-compatible filter engine
├── DownloadEngine.kt   # download manager
├── ai/                 # AI assistant
├── ctab/               # mini browser for links from other apps (Custom Tabs)
├── db/                 # Room database: bookmarks, history, passwords, settings…
├── files/              # file manager
├── panels/             # History, Bookmarks, Downloads, Passwords… panels
├── player/             # media playback
├── proxy/              # WireGuard / AmneziaWG VPN, proxy
├── settings/           # settings screens
├── tasks/              # reminders and tasks
├── ui/                 # home page, tab switcher, sheets, menus
├── userscripts/        # userscript support
├── viewer/             # photo, video and PDF viewers
└── widget/             # home-screen widgets
```

## License

Zephyr Browser is free software under the **GNU General Public License v3.0** — see [LICENSE](./LICENSE).
You may use, study, change and share it; versions you distribute must stay under GPL-3.0 with their source code available.

## Credits

- [WireGuard](https://www.wireguard.com/) and [AmneziaWG](https://github.com/amnezia-vpn/amneziawg-android) — VPN tunnels
- [Vosk](https://alphacephei.com/vosk/) — offline speech recognition
- [ZXing](https://github.com/zxing/zxing) — QR decoding
- [PdfBox-Android](https://github.com/TomRoush/PdfBox-Android) — PDF support
- [Open-Meteo](https://open-meteo.com/) — weather
- [Material Design Icons](https://github.com/google/material-design-icons)

---

<div align="center"><i>Zephyr Browser — lightweight, private, yours.</i></div>
