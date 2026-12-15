package com.example.omnidex

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File

data class UpdateInfo(val tag: String, val title: String, val notes: String, val apkUrl: String, val size: Long, val pageUrl: String)

sealed interface UpdateState {
    object Idle : UpdateState
    object Checking : UpdateState
    data class UpToDate(val current: String) : UpdateState
    data class Available(val info: UpdateInfo, val current: String) : UpdateState
    data class Downloading(val percent: Int) : UpdateState
    data class NeedPermission(val file: File) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/** In-app updater: checks the latest GitHub Release, downloads the APK and hands it to the system installer. */
object Updater {
    val state = mutableStateOf<UpdateState>(UpdateState.Idle)
    private val client = OkHttpClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("omnidex", 0)
    fun repo(ctx: Context): String = prefs(ctx).getString("update_repo", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.GITHUB_REPO
    fun setRepo(ctx: Context, v: String) { prefs(ctx).edit().putString("update_repo", v.trim()).apply() }

    @Suppress("DEPRECATION")
    fun currentVersion(ctx: Context): String = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0" } catch (e: Exception) { "0" }

    private fun nums(v: String) = Regex("""\d+""").findAll(v).map { it.value.toInt() }.toList()
    private fun isNewer(remote: String, local: String): Boolean {
        val a = nums(remote); val b = nums(local)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Silent check at most every 12h; only shows a dialog when a newer release exists. */
    fun autoCheck(ctx: Context) {
        val last = prefs(ctx).getLong("update_last", 0)
        if (System.currentTimeMillis() - last < 12 * 3600_000L) return
        check(ctx, manual = false)
    }

    fun check(ctx: Context, manual: Boolean) {
        val repo = repo(ctx)
        if (!repo.contains("/") || repo.startsWith("OWNER/")) {
            if (manual) state.value = UpdateState.Failed("GitHub repo not set. Enter it in Settings (format: owner/repo).")
            return
        }
        if (manual) state.value = UpdateState.Checking
        scope.launch {
            try {
                val info = withContext(Dispatchers.IO) { fetchLatest(repo) }
                prefs(ctx).edit().putLong("update_last", System.currentTimeMillis()).apply()
                val cur = currentVersion(ctx)
                state.value = when {
                    info != null && isNewer(info.tag, cur) -> UpdateState.Available(info, cur)
                    manual -> UpdateState.UpToDate(cur)
                    else -> UpdateState.Idle
                }
            } catch (e: Exception) {
                state.value = if (manual) UpdateState.Failed(e.message ?: "Failed to check for updates") else UpdateState.Idle
            }
        }
    }

    private fun fetchLatest(repo: String): UpdateInfo? {
        val req = Request.Builder().url("https://api.github.com/repos/$repo/releases/latest")
            .header("Accept", "application/vnd.github+json").build()
        client.newCall(req).execute().use { r ->
            if (r.code == 404) throw Exception("Release not found. Make sure the repo is public and has a GitHub Release.")
            if (!r.isSuccessful) throw Exception("GitHub HTTP ${r.code}")
            val o = JSONObject(r.body?.string().orEmpty())
            val assets = o.optJSONArray("assets")?.objs().orEmpty().filter { it.optString("name").endsWith(".apk") }
            val apk = assets.firstOrNull { it.optString("name").contains("release", true) } ?: assets.firstOrNull() ?: return null
            return UpdateInfo(
                tag = o.optString("tag_name"), title = o.optString("name").ifBlank { o.optString("tag_name") },
                notes = if (o.isNull("body")) "" else o.optString("body"),
                apkUrl = apk.optString("browser_download_url"), size = apk.optLong("size"), pageUrl = o.optString("html_url")
            )
        }
    }

    fun downloadAndInstall(activity: Activity, info: UpdateInfo) {
        state.value = UpdateState.Downloading(0)
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val dir = File(activity.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                    val out = File(dir, "update.apk")
                    client.newCall(Request.Builder().url(info.apkUrl).build()).execute().use { r ->
                        if (!r.isSuccessful) throw Exception("Download failed (HTTP ${r.code})")
                        val body = r.body ?: throw Exception("Empty response")
                        val total = body.contentLength().takeIf { it > 0 } ?: info.size
                        var done = 0L; var lastPct = -1
                        body.byteStream().use { input ->
                            out.outputStream().use { o ->
                                val buf = ByteArray(32 * 1024)
                                while (true) {
                                    val n = input.read(buf); if (n < 0) break
                                    o.write(buf, 0, n); done += n
                                    if (total > 0) {
                                        val pct = (done * 100 / total).toInt()
                                        if (pct != lastPct) { lastPct = pct; withContext(Dispatchers.Main) { state.value = UpdateState.Downloading(pct) } }
                                    }
                                }
                            }
                        }
                    }
                    out
                }
                install(activity, file)
            } catch (e: Exception) {
                state.value = UpdateState.Failed(e.message ?: "Download failed")
            }
        }
    }

    fun install(activity: Activity, file: File) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            state.value = UpdateState.NeedPermission(file)
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            return
        }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        activity.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        state.value = UpdateState.Idle
    }
}

@Composable
fun UpdateDialogs() {
    val activity = LocalContext.current as Activity
    val dismiss = { Updater.state.value = UpdateState.Idle }
    when (val s = Updater.state.value) {
        UpdateState.Idle -> {}
        UpdateState.Checking -> AlertDialog(onDismissRequest = dismiss, title = { Text("Checking for updates…") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
        is UpdateState.UpToDate -> AlertDialog(onDismissRequest = dismiss, title = { Text("You're up to date") },
            text = { Text("Installed version: ${s.current}") }, confirmButton = { TextButton(dismiss) { Text("OK") } })
        is UpdateState.Available -> AlertDialog(
            onDismissRequest = dismiss, title = { Text("Update available: ${s.info.tag}") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Installed ${s.current} → ${s.info.tag}", style = MaterialTheme.typography.bodyMedium)
                    if (s.info.size > 0) Text("Installed size: ${"%.1f".format(s.info.size / 1048576.0)} MB", style = MaterialTheme.typography.bodySmall)
                    if (s.info.notes.isNotBlank()) Text(s.info.notes.take(1500), style = MaterialTheme.typography.bodySmall)
                    Text("The update installs over the old app; your login and data are kept.", style = MaterialTheme.typography.labelSmall)
                }
            },
            confirmButton = { TextButton({ Updater.downloadAndInstall(activity, s.info) }) { Text("Download & install") } },
            dismissButton = {
                Column {
                    TextButton({ openCustomTab(activity, s.info.pageUrl); dismiss() }) { Text("View on GitHub") }
                    TextButton(dismiss) { Text("Later") }
                }
            }
        )
        is UpdateState.Downloading -> AlertDialog(onDismissRequest = {}, title = { Text("Downloading update… ${s.percent}%") },
            text = { LinearProgressIndicator(progress = { s.percent / 100f }, modifier = Modifier.fillMaxWidth()) }, confirmButton = {})
        is UpdateState.NeedPermission -> AlertDialog(
            onDismissRequest = dismiss, title = { Text("Allow installation") },
            text = { Text("Turn on “Allow from this source” for Omnidex GA in the settings that open, go back to the app, then tap Continue.") },
            confirmButton = { TextButton({ Updater.install(activity, s.file) }) { Text("Continue") } },
            dismissButton = { TextButton(dismiss) { Text("Cancel") } })
        is UpdateState.Failed -> AlertDialog(onDismissRequest = dismiss, title = { Text("Update failed") },
            text = { Text(s.message) }, confirmButton = { TextButton(dismiss) { Text("OK") } })
    }
}
