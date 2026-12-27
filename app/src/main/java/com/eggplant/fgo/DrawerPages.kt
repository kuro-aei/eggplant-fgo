package com.eggplant.fgo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
private fun Heading(title: String) {
    Text(title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun Guide() {
    val uri = LocalUriHandler.current
    var showTips by rememberSaveable { mutableStateOf(false) }
    var linkFailed by rememberSaveable { mutableStateOf(false) }

    Panel {
        Heading("Shizuku Setup (Rootless Devices — Android 11+)")
        Detail("Android 11+ blocks apps from editing game folders, so you need Shizuku if your phone isn't rooted.")
        Detail(
            "1. Install Shizuku.\n" +
                "2. Open Settings → About phone and tap Build number 7 times to unlock Developer options.\n" +
                "3. Go to Settings → Developer options and turn on Wireless debugging (needs Wi-Fi).\n" +
                "4. Open Shizuku, tap Pairing, then tap Pair device with pairing code in Wireless debugging and enter the 6-digit code.\n" +
                "5. Go back to Shizuku and tap Start.\n" +
                "6. Open Eggplant, tap Install, and allow Shizuku when asked."
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton({
                linkFailed = runCatching { uri.openUri("https://shizuku.rikka.app/download/") }.isFailure
            }) { Text("Get Shizuku") }
            TextButton({
                linkFailed = runCatching { uri.openUri("https://shizuku.rikka.app/guide/setup/") }.isFailure
            }) { Text("Setup Guide") }
            TextButton({ showTips = !showTips }) {
                Text(if (showTips) "Hide tips" else "Device tips")
            }
        }
        if (linkFailed) Detail("Open shizuku.rikka.app in your browser.")
        if (showTips) {
            Detail("Samsung · Keep Shizuku out of Sleeping apps.")
            Detail("Xiaomi / HyperOS · Allow background activity and turn on USB debugging (Security settings).")
            Detail("OnePlus · Turn off Permission monitoring in Developer options.")
        }
    }

    Panel {
        Heading("Rooted Devices & Android 8–10")
        Detail("• Rooted: No Shizuku needed. Tap Install and grant root when asked.\n• Android 8–10: No Shizuku needed. Tap Install and allow storage access.")
    }

    Panel {
        Heading("Game Updates")
        Detail(
            "1. Open Fate/Grand Order and let the game download finish.\n" +
                "2. Close Fate/Grand Order.\n" +
                "3. Open Eggplant and tap Install."
        )
    }
}

@Composable
internal fun Restore(busy: Boolean, restore: () -> Unit) {
    Panel {
        Heading("Reset to Original")
        Detail("Close Fate/Grand Order, then tap Reset to Original.")
        Detail("If this doesn't work (for example, after a game update), just use Clear Cache on the FGO title screen to redownload the original files.")
        Action("Reset to Original", !busy, restore)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun About() {
    val uri = LocalUriHandler.current
    var linkFailed by rememberSaveable { mutableStateOf(false) }

    Panel {
        Heading("Navigation")
        Detail("Tap Install next to UI & Game data or Story on the main screen. Use the ☰ menu for setup steps or to Reset to Original.")
    }

    Panel {
        Heading("Translations")
        Detail("• English: Official EN for Singularities 1–7, Part 1.5, Lostbelts 1–7, OC 1–3, Interludes, Events, Servants, and menus. AI translation for Ordeal Call 4, Final Chapter, and After-Time (using Opus 5.6).")
        Detail("• Français: Full AI translation (using Sonnet 5.6), guided by a lore glossary based on the French TYPE-MOON Wiki & FuyukiTrad conventions.")
        Detail("• Español (Latinoamérica): Full AI translation (using Sonnet 5.6), guided by a lore glossary based on the Spanish TYPE-MOON Wiki & LATAM community conventions.")
    }

    Panel {
        Heading("Credits")
        Detail(
            "• Atlas Academy (game data & NA scripts)\n" +
                "• chaldea-data (Servant, skill, and CE names)\n" +
                "• Shizuku (rootless file access)"
        )
    }

    Panel {
        Heading("Support")
        Detail("If you'd like to help cover hosting and translation costs:")
        TextButton({
            linkFailed = runCatching { uri.openUri("https://ko-fi.com/eggplantfgo") }.isFailure
        }) { Text("Donate") }
        if (linkFailed) Detail("Open ko-fi.com/eggplantfgo in your browser.")
    }

    Panel {
        Heading("Disclaimer")
        Detail("Eggplant is an unofficial, free fan project. Not affiliated with TYPE-MOON, Aniplex, or Lasengle. All Fate/Grand Order assets belong to their respective owners.")
    }
}
