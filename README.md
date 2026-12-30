# Eggplant

**Eggplant** is a free, open-source, rootless translation installer for **Fate/Grand Order JP** (`com.aniplex.fategrandorder`) and JP BetterFGO builds — currently supporting **English**, **Français**, **Español (Latinoamérica)**, and **Português (Brasil)**.

## Features
- **Rootless:** Uses [Shizuku](https://shizuku.rikka.app/) to access FGO's game files on Android 11+ (no root required).
- **Modular 1-Tap Packs:**
  - **UI & Game data:** Servant info, CEs, missions, menus, etc.
  - **Story:** Singularities 1–7, Part 1.5, Lostbelts 1–7, Ordeal Call 1–4, Final Chapter, After-Time, Interludes & Events.
- **1-Tap Reset:** Automatically backs up original files before first install so you can revert to stock Japanese anytime.

## Translations
- **English:** Official EN for Singularities 1–7, Part 1.5, Lostbelts 1–7, OC 1–3, Interludes, Events, Servants, and menus. AI translation for Ordeal Call 4, Final Chapter, and After-Time (using Opus 5.6).
- **Français:** Full AI translation (using Sonnet 5.6), guided by a lore glossary based on the French TYPE-MOON Wiki & FuyukiTrad conventions.
- **Español (Latinoamérica):** Full AI translation (using Sonnet 5.6), guided by a lore glossary based on the Spanish TYPE-MOON Wiki & LATAM community conventions.
- **Português (Brasil):** Full AI translation (using Sonnet 5.6), guided by a lore glossary based on Brazilian Portuguese TYPE-MOON Wiki & Projeto Chaldea BR conventions.

## Installation
1. Download the latest APK from [Releases](https://github.com/kuro-aei/eggplant-fgo/releases) and install it.
2. Install and start [Shizuku](https://shizuku.rikka.app/download/) (via Wireless Debugging on Android 11+).
3. Open **Eggplant**, pick your language, tap **Install** next to **UI & Game data** and/or **Story**, and allow Shizuku access when prompted.
4. Launch **Fate/Grand Order JP**.

## Updating After an FGO JP Patch
1. Open Fate/Grand Order JP and let it finish downloading any in-game update.
2. Close the game, open **Eggplant**, and tap **Update** when a new pack is available.

## Feedback & Contributing
- **Report a bug or translation mistake:** Open an [Issue](https://github.com/kuro-aei/eggplant-fgo/issues) with the screen/chapter, current text (or screenshot), and suggested fix.
- **Request a new language:** Open an [Issue](https://github.com/kuro-aei/eggplant-fgo/issues) letting us know which language you'd like to see next.
- **Contribute:** See [CONTRIBUTING.md](CONTRIBUTING.md) for guidelines. All submissions are reviewed and require approval before merging.

## Build from Source
```sh
./gradlew testDebugUnitTest assembleDebug assembleRelease lintDebug
```

## Disclaimer & Licenses
Eggplant is a free, unofficial, non-commercial fan translation tool. It is not affiliated with, endorsed by, or associated with **TYPE-MOON**, **Aniplex**, or **Lasengle**. Fate/Grand Order and all related names, characters, and assets are the property of their respective copyright holders.

- **App source code:** [MIT License](LICENSE)
- **Fan translation text:** CC BY-NC-SA 4.0
- **Credits:** [Atlas Academy](https://atlasacademy.io/), [chaldea-data](https://github.com/chaldea-center/chaldea-data) (MIT), [Shizuku](https://shizuku.rikka.app/), BouncyCastle, and Apache Commons Compress.
