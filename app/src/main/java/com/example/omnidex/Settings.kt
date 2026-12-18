package com.example.omnidex

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** App-wide settings: language, Google sign-in compatibility, login session backup, updates, image cache. */
@Composable
fun SettingsScreen(web: OmniWeb) {
    val activity = LocalContext.current as Activity
    var exportAsk by remember { mutableStateOf(false) }
    var cacheTick by remember { mutableIntStateOf(0) }
    val importing = web.importText.value != null

    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)

        Section("Language") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(Lang.code.value == "en", { Lang.set(activity, "en") }, { Text("English") })
                FilterChip(Lang.code.value == "id", { Lang.set(activity, "id") }, { Text("Bahasa Indonesia") })
            }
            Text("Optional: type an Indonesian or English UI; card names and rules text stay in English.", style = MaterialTheme.typography.bodySmall)
        }

        if (isTablet()) Section("Navigation rail (tablet)") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!UiPrefs.railRight.value, { UiPrefs.setRailRight(activity, false) }, { Text("Left") })
                FilterChip(UiPrefs.railRight.value, { UiPrefs.setRailRight(activity, true) }, { Text("Right") })
            }
        }

        Section("Sign-in") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Google sign-in compatibility mode")
                    Text("Makes the WebView look like Chrome so Google allows sign-in. Not an official Google feature; it may stop working at any time.",
                        style = MaterialTheme.typography.bodySmall)
                }
                Switch(web.compatLogin.value, { web.setCompat(it) })
            }
        }

        Section("Login session") {
            Text("WebView cookies are lost when the app is uninstalled. Save the session to an encrypted file and restore it after reinstalling. Best effort: if the site stores tokens elsewhere you may need to sign in again.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton({ exportAsk = true }, Modifier.fillMaxWidth()) { Text("Save login session to file…") }
            OutlinedButton({ web.pickSessionFile() }, Modifier.fillMaxWidth()) { Text("Restore session from file…") }
            OutlinedButton({ web.clearSession() }, Modifier.fillMaxWidth()) { Text("Log out / clear cookies") }
        }

        Section("App updates") {
            var repoText by remember { mutableStateOf(Updater.repo(activity)) }
            OutlinedTextField(repoText, { repoText = it; Updater.setRepo(activity, it) }, singleLine = true,
                label = { Text("GitHub repo (owner/name)") }, modifier = Modifier.fillMaxWidth())
            Button({ Updater.check(activity, manual = true) }, Modifier.fillMaxWidth()) {
                Text("Check for updates (version ${Updater.currentVersion(activity)})")
            }
        }

        Section("Image cache") {
            val info = remember(cacheTick) { ThumbCache.count() to ThumbCache.sizeBytes() / 1024 }
            Text("${info.first} images • ${info.second} KB", style = MaterialTheme.typography.bodyMedium)
            OutlinedButton({ ThumbCache.clear(); cacheTick++ }, Modifier.fillMaxWidth()) { Text("Clear image cache") }
        }

        Section("About") { Text("Omnidex GA — wrapper for omni.gatcg.com with Grand Archive tools.", style = MaterialTheme.typography.bodySmall) }
        Spacer(Modifier.height(8.dp + LocalBottomInset.current))
    }

    if (exportAsk || importing) {
        PassphraseDialog(
            title = if (importing) "Session file passphrase" else "Create a passphrase to encrypt",
            minLen = if (importing) 1 else 4,
            onDismiss = { exportAsk = false; web.importText.value = null }
        ) { p ->
            if (importing) web.importSession(p)?.let { web.toast(it) } else { web.exportSession(p); exportAsk = false }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}
