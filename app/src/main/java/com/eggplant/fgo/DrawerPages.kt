package com.eggplant.fgo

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
        Heading("Shizuku Setup (No Root)")
        Detail("1. Install Shizuku on your phone.")
        TextButton({
            linkFailed = runCatching { uri.openUri("https://shizuku.rikka.app/download/") }.isFailure
        }) { Text("Get Shizuku") }
        if (linkFailed) Detail("Open shizuku.rikka.app/download in your browser.")
        Detail("2. Enable Wireless Debugging in Developer Options, then pair and start Shizuku.")
        Detail("3. Return to Eggplant, tap Install on UI or Story, and allow Shizuku access when prompted.")
        TextButton({ showTips = !showTips }) {
            Text(if (showTips) "Hide device tips" else "Show device tips")
        }
        if (showTips) {
            Detail("Samsung · Keep Shizuku out of Sleeping apps.")
            Detail("Xiaomi / HyperOS · Allow background activity and enable USB debugging (Security settings).")
            Detail("OnePlus · Turn off Permission monitoring in Developer Options.")
        }
    }

    Panel {
        Heading("After FGO Game Updates")
        Detail("Open Fate/Grand Order to finish downloading any game update, close the game, then tap Update in Eggplant.")
        Detail("Eggplant automatically backs up your original files before the first install and safely skips any bundle waiting for a patch update.")
    }
}

@Composable
internal fun Restore(busy: Boolean, restore: () -> Unit) {
    Panel {
        Heading("Restore Original JP")
        Detail("Restores your automatically backed-up Japanese files and removes patched story bundles. Keep Fate/Grand Order closed until it finishes.")
        Detail("If the game has updated since your backup, use Clear Cache on the FGO title screen to redownload stock files.")
        Action("Restore Original JP", !busy, restore)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun About() {
    Panel {
        Heading("Quick Navigation")
        Detail("• Tap Install next to UI & Game Data or Story on the home screen to apply English patches.\n• Open the ☰ menu for Shizuku setup instructions or to restore original Japanese files.")
    }

    Panel {
        Heading("Disclaimer")
        Detail("Eggplant is a free, unofficial, non-commercial fan translation tool. It is not affiliated with, endorsed by, or associated with TYPE-MOON, Aniplex, or Lasengle. Fate/Grand Order and all related names, characters, and assets are the property of their respective copyright holders.")
    }

    Panel {
        Heading("Translations & Credits")
        Detail("Uses official English game text where available and glossary-assisted English translations for Japanese-only chapters.")
        Detail("Credits: Atlas Academy, chaldea-data (MIT), Shizuku, BouncyCastle, and Apache Commons Compress.")
        Detail("Licenses: App code (MIT) · Fan translation text (CC BY-NC-SA 4.0)")
    }
}
