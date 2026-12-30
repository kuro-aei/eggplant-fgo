package com.eggplant.fgo

const val WORKER_BASE_URL = "https://raspy-flower-1f47.dcxwww.workers.dev"
const val MANIFEST_URL = "$WORKER_BASE_URL/manifest.json"
const val DONATE_URL = "https://ko-fi.com/eggplantfgo"
const val VANILLA_PACKAGE = "com.aniplex.fategrandorder"

// JP clients only: the packs are built for the JP game, so ".en" builds are deliberately left out.
internal val GAME_TARGETS = linkedMapOf(
    VANILLA_PACKAGE to "Fate/Grand Order JP",
    "io.rayshift.betterfgo" to "BetterFGO (Rayshift)",
    "io.zest.betterfgo" to "BetterFGO (Zest)",
    "io.azuriyale.betterfgo" to "BetterFGO (Azuriyale)"
)

// Set by the app process, and again inside the Shizuku process through IFileBridge.selectGame.
@Volatile
internal var activeGamePackage = VANILLA_PACKAGE
