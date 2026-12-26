# Eggplant

**Eggplant** is a free, open-source, rootless English localization installer for the unmodified stock Android app **Fate/Grand Order JP** (`com.aniplex.fategrandorder`).

## Features
- **Stock APK & Rootless:** Uses [Shizuku](https://shizuku.rikka.app/) on Android 8–16 (with automatic Root fallback) — no modified APK, no root required.
- **Modular 1-Tap Packs:**
  - **UI & Game Data (English):** Servants, Skills, Noble Phantasms, Craft Essences, Command Codes, Menus, Missions & Da Vinci Shop.
  - **Story (English):** Singularities 1–7, Part 1.5, Lostbelts 1–7, Ordeal Call 1–4, Final Chapter, After-Time, Interludes & Events.
- **Update-Safe Patching:** Verifies every bundle's `(size, crc32)` against your phone's live game index before installing and updates `AssetStorage` in-place — zero extra game downloads and no cache corruption when FGO updates.
- **1-Tap Restore:** Automatically backs up original files before first install so you can revert to stock Japanese anytime.

## Installation
1. Download the latest APK from [Releases](https://github.com/kuro-aei/eggplant-fgo/releases) and install it.
2. Install and start [Shizuku](https://shizuku.rikka.app/download/) (via Wireless Debugging on Android 11+).
3. Open **Eggplant**, tap **Install** next to **UI & Game Data (English)** and/or **Story (English)**, and allow Shizuku access when prompted.
4. Launch **Fate/Grand Order JP**.

## Updating After an FGO JP Patch
1. Open Fate/Grand Order JP and let it finish downloading any in-game update.
2. Close the game, open **Eggplant**, and tap **Update** when a new pack is available.

## Contributing Translations
Want to fix a typo, improve a line, or help add a new language? See [CONTRIBUTING.md](CONTRIBUTING.md). All submissions are reviewed and require maintainer approval before merging.

## Build from Source
```sh
./gradlew testDebugUnitTest assembleDebug assembleRelease lintDebug
```

## Disclaimer & Licenses
Eggplant is a free, unofficial, non-commercial fan translation tool. It is not affiliated with, endorsed by, or associated with **TYPE-MOON**, **Aniplex**, or **Lasengle**. Fate/Grand Order and all related names, characters, and assets are the property of their respective copyright holders.

- **App source code:** [MIT License](LICENSE)
- **Fan translation text:** CC BY-NC-SA 4.0
- **Credits:** [Atlas Academy](https://atlasacademy.io/), [chaldea-data](https://github.com/chaldea-center/chaldea-data) (MIT), [Shizuku](https://shizuku.rikka.app/), BouncyCastle, and Apache Commons Compress.
