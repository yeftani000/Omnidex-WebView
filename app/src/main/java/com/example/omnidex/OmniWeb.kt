package com.example.omnidex

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.ViewGroup
import android.widget.Toast
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

const val OMNI_HOME = "https://omni.gatcg.com/"

/** Hosts that stay inside the WebView (site itself + login providers). Everything else opens in a Custom Tab. */
private val STAY_HOSTS = listOf(
    "gatcg.com",
    "google.com", "gstatic.com", "googleusercontent.com", "googleapis.com",
    "apple.com", "discord.com", "facebook.com"
)

private fun hostMatches(host: String, suffix: String) = host == suffix || host.endsWith(".$suffix")

private fun staysInApp(uri: Uri): Boolean {
    val host = uri.host?.lowercase().orEmpty()
    if (host.isEmpty()) return true
    // Google Maps etc. should open externally, not as part of login
    if (hostMatches(host, "google.com") && (host.startsWith("maps.") || (uri.path ?: "").startsWith("/maps"))) return false
    return STAY_HOSTS.any { hostMatches(host, it) }
}

fun openCustomTab(activity: Activity, url: String) {
    try {
        CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(activity, Uri.parse(url))
    } catch (e: Exception) {
        try { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) {}
    }
}

/** Remove the "; wv" and "Version/x.y" tokens so the UA looks like Chrome Mobile. */
private fun chromeLikeUa(ua: String) = ua.replace("; wv", "").replace(Regex(" Version/\\d+(\\.\\d+)*"), "")

data class IdCand(val id: String, val src: String)
data class OmniIds(
    val events: List<IdCand> = emptyList(),
    val players: List<IdCand> = emptyList(),
    val lastEvent: String? = null,
    val lastPlayer: String? = null,
)

private val SESSION_URLS = listOf(
    "https://omni.gatcg.com", "https://gatcg.com", "https://www.gatcg.com",
    "https://api.gatcg.com", "https://accounts.gatcg.com", "https://login.gatcg.com"
)

private const val DUMP_LS_JS = """(function(){var o={};try{if(location.hostname==='omni.gatcg.com'){for(var i=0;i<localStorage.length;i++){var k=localStorage.key(i);o[k]=localStorage.getItem(k)}}}catch(e){}return JSON.stringify(o)})()"""

private const val SCAN_JS = """(function(){var r={ev:[],evLinks:[],pl:[],plLinks:[],mine:[]};
function add(a,v){v=String(v);if(/^[0-9]{1,9}$/.test(v)&&a.indexOf(v)<0&&a.length<12)a.push(v)}
var reE=/\/events?\/([0-9]+)/i,reP=/\/(?:players?|profiles?|users?|members?)\/([0-9]+)/i,m;
m=location.pathname.match(reE);if(m)add(r.ev,m[1]);
m=location.pathname.match(reP);if(m)add(r.pl,m[1]);
m=location.search.match(/[?&](?:event|eventId|event_id)=([0-9]+)/i);if(m)add(r.ev,m[1]);
m=location.search.match(/[?&](?:player|playerId|player_id)=([0-9]+)/i);if(m)add(r.pl,m[1]);
try{var lk=document.querySelectorAll('a[href]');for(var i=0;i<lk.length&&i<400;i++){var h=lk[i].getAttribute('href')||'';m=h.match(reE);if(m)add(r.evLinks,m[1]);m=h.match(reP);if(m)add(r.plLinks,m[1]);}}catch(e){}
function walk(o,d){if(!o||d>5||typeof o!=='object')return;for(var k in o){var v=o[k];if(/^(player_?id|omnidex_?id|user_?id)$/i.test(k)&&(typeof v==='number'||typeof v==='string'))add(r.mine,v);if(v&&typeof v==='object')walk(v,d+1);}}
try{[localStorage,sessionStorage].forEach(function(s){for(var i=0;i<s.length;i++){var v=s.getItem(s.key(i));try{walk(JSON.parse(v),0)}catch(e){}}})}catch(e){}
return JSON.stringify(r)})()"""

class OmniWeb(
    private val activity: Activity,
    private val pickFile: (Intent) -> Boolean,
    private val requestLocation: () -> Unit,
    private val createDoc: (String) -> Unit,
    private val openDoc: () -> Unit,
) {
    private val prefs = activity.getSharedPreferences("omnidex", 0)
    private val main = Handler(Looper.getMainLooper())

    val currentUrl = mutableStateOf(OMNI_HOME)
    val progress = mutableIntStateOf(0)
    val canGoBack = mutableStateOf(false)
    val popup = mutableStateOf<WebView?>(null)
    val loginBlocked = mutableStateOf(false)
    val compatLogin = mutableStateOf(prefs.getBoolean("compat_login", true))
    val ids = mutableStateOf(OmniIds())
    private val scanRunnable = Runnable { scanIds() }
    val importText = mutableStateOf<String?>(null)   // encrypted session file waiting for a passphrase
    private var pendingExport: String? = null
    private var pendingLs: String? = null            // localStorage to inject after restoring a session

    var fileCb: ValueCallback<Array<Uri>>? = null
    private var geoPending: Pair<String, GeolocationPermissions.Callback>? = null

    val webView: WebView = createWebView(isPopup = false).also { it.loadUrl(OMNI_HOME) }

    // ---------- public API ----------
    fun goBack() {
        if (popup.value != null) closePopup()
        else if (webView.canGoBack()) webView.goBack()
    }
    fun reload() = webView.reload()
    fun onPause() { webView.onPause(); CookieManager.getInstance().flush() }
    fun onResume() = webView.onResume()
    fun destroy() { closePopup(); webView.destroy() }

    fun loadUrl(url: String) { webView.loadUrl(url) }

    // ---------- login session backup / restore (survives uninstall / signature change) ----------
    fun toast(m: String) = Toast.makeText(activity, m, Toast.LENGTH_LONG).show()
    fun pickSessionFile() = openDoc()

    fun exportSession(pass: String) {
        webView.evaluateJavascript(DUMP_LS_JS) { raw ->
            val cookies = JSONObject()
            SESSION_URLS.forEach { u -> CookieManager.getInstance().getCookie(u)?.let { cookies.put(u, it) } }
            val o = JSONObject().put("v", 1).put("cookies", cookies)
            runCatching { (JSONTokener(raw ?: "null").nextValue() as? String)?.let { o.put("ls", JSONObject(it)) } }
            if (cookies.length() == 0 && !o.has("ls")) { toast("Belum ada sesi login untuk disimpan. Login dulu."); return@evaluateJavascript }
            pendingExport = SessionCrypto.encrypt(o.toString(), pass)
            createDoc("omnidex-session.bin")
        }
    }

    fun writeExport(uri: Uri) {
        try {
            activity.contentResolver.openOutputStream(uri)?.use { it.write((pendingExport ?: "").toByteArray()) }
            toast("Sesi tersimpan (terenkripsi). Simpan file ini di tempat aman.")
        } catch (e: Exception) { toast("Gagal menyimpan: ${e.message}") }
        pendingExport = null
    }

    fun readImport(uri: Uri) {
        try {
            importText.value = activity.contentResolver.openInputStream(uri)?.use { String(it.readBytes()) }
        } catch (e: Exception) { toast("Gagal membaca file: ${e.message}") }
    }

    /** @return error message, or null when restored. */
    fun importSession(pass: String): String? {
        val enc = importText.value ?: return "Tidak ada file"
        val json = try { SessionCrypto.decrypt(enc, pass) } catch (e: Exception) { return "Passphrase salah atau file rusak" }
        val o = JSONObject(json)
        val cm = CookieManager.getInstance()
        o.optJSONObject("cookies")?.let { c ->
            c.keys().forEach { url ->
                c.getString(url).split("; ").forEach { pair -> cm.setCookie(url, "$pair; Max-Age=2592000; Path=/; Secure") }
            }
        }
        cm.flush()
        pendingLs = o.optJSONObject("ls")?.toString()
        importText.value = null
        webView.loadUrl(OMNI_HOME)
        toast("Sesi dipulihkan.")
        return null
    }

    /** Reads Player/Event IDs from the current page (URL, links, and the logged-in account's storage). */
    fun scanIds(done: ((OmniIds) -> Unit)? = null) {
        webView.evaluateJavascript(SCAN_JS) { raw ->
            val p = parseScan(raw)
            val old = ids.value
            val nv = OmniIds(
                p.events, p.players,
                lastEvent = p.events.firstOrNull { it.src == "halaman ini" }?.id ?: old.lastEvent,
                lastPlayer = p.players.firstOrNull { it.src == "akun login" }?.id
                    ?: p.players.firstOrNull { it.src == "halaman ini" }?.id ?: old.lastPlayer
            )
            ids.value = nv
            done?.invoke(nv)
        }
    }

    private fun scheduleScan() { main.removeCallbacks(scanRunnable); main.postDelayed(scanRunnable, 900) }

    private fun parseScan(raw: String?): OmniIds {
        return try {
            val str = JSONTokener(raw ?: "null").nextValue() as? String ?: return OmniIds()
            val o = JSONObject(str)
            fun list(a: JSONArray?, src: String) = (0 until (a?.length() ?: 0)).map { IdCand(a!!.optString(it), src) }
            OmniIds(
                events = (list(o.optJSONArray("ev"), "halaman ini") + list(o.optJSONArray("evLinks"), "link di halaman")).distinctBy { it.id },
                players = (list(o.optJSONArray("pl"), "halaman ini") + list(o.optJSONArray("mine"), "akun login") +
                    list(o.optJSONArray("plLinks"), "link di halaman")).distinctBy { it.id }
            )
        } catch (e: Exception) { OmniIds() }
    }

    fun setCompat(on: Boolean) {
        compatLogin.value = on
        prefs.edit().putBoolean("compat_login", on).apply()
        applyUserAgent(webView)
        loginBlocked.value = false
        webView.reload()
    }

    /** Log out = wipe cookies + web storage. */
    fun clearSession() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
        webView.clearCache(true)
        loginBlocked.value = false
        webView.loadUrl(OMNI_HOME)
    }

    fun onLocationResult(granted: Boolean) {
        geoPending?.let { (origin, cb) -> cb.invoke(origin, granted, false) }
        geoPending = null
    }

    fun closePopup() {
        val p = popup.value ?: return
        popup.value = null
        main.post {
            (p.parent as? ViewGroup)?.removeView(p)
            p.destroy()
        }
    }

    fun detach(): WebView {
        (webView.parent as? ViewGroup)?.removeView(webView)
        return webView
    }

    // ---------- internals ----------
    private fun applyUserAgent(wv: WebView) {
        wv.settings.userAgentString =
            if (compatLogin.value) chromeLikeUa(WebSettings.getDefaultUserAgent(activity)) else null
    }

    private fun checkBlocked(url: String?) {
        if (url == null) return
        if (url.contains("disallowed_useragent") || url.contains("/signin/rejected") || url.contains("deniedsigninrejected"))
            loginBlocked.value = true
    }

    /** @return true when the navigation was handled outside the WebView. */
    private fun handleNav(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return false
        return when (scheme) {
            "http", "https" -> if (staysInApp(uri)) false else { openCustomTab(activity, uri.toString()); true }
            "about", "blob", "data", "javascript", "file" -> false
            "intent" -> {
                try {
                    val i = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
                    i.addCategory(Intent.CATEGORY_BROWSABLE); i.component = null; i.selector = null
                    activity.startActivity(i)
                } catch (_: Exception) {}
                true
            }
            else -> {
                try { activity.startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (_: Exception) {}
                true
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(isPopup: Boolean): WebView {
        val wv = WebView(activity)
        wv.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        wv.setBackgroundColor(0xFF0B1220.toInt())
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)   // needed for Google "popup" sign-in
            builtInZoomControls = false
        }
        applyUserAgent(wv)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            // Don't send X-Requested-With: <package> (Google uses it to detect embedded WebViews)
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(wv.settings, emptySet())
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        wv.setDownloadListener { u, _, _, _, _ ->
            try { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (_: Exception) {}
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.isForMainFrame && handleNav(request.url)

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                checkBlocked(url)
                if (isPopup) {
                    val u = Uri.parse(url)
                    if (u.scheme?.startsWith("http") == true && !staysInApp(u)) {
                        openCustomTab(activity, url); closePopup()
                    }
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                CookieManager.getInstance().flush()
                if (!isPopup) {
                    canGoBack.value = view.canGoBack(); scheduleScan()
                    val ls = pendingLs
                    if (ls != null && Uri.parse(url).host == "omni.gatcg.com") {
                        pendingLs = null
                        view.evaluateJavascript("(function(){try{var d=$ls;for(var k in d)localStorage.setItem(k,d[k]);return 1}catch(e){return 0}})()") { view.reload() }
                    }
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (!isPopup) { currentUrl.value = url; canGoBack.value = view.canGoBack(); scheduleScan() }
                checkBlocked(url)
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (!isPopup) progress.intValue = newProgress
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                closePopup()
                val child = createWebView(isPopup = true)
                popup.value = child
                (resultMsg.obj as WebView.WebViewTransport).webView = child
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView) {
                if (window === popup.value) closePopup()
            }

            override fun onShowFileChooser(
                webView: WebView, filePathCallback: ValueCallback<Array<Uri>>, params: FileChooserParams
            ): Boolean {
                fileCb?.onReceiveValue(null)
                fileCb = filePathCallback
                return try { pickFile(params.createIntent()) } catch (e: Exception) { fileCb = null; false }
            }

            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                val ok = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                    .any { ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED }
                if (ok) callback.invoke(origin, true, false)
                else { geoPending = origin to callback; requestLocation() }
            }
        }
        return wv
    }
}

@Composable
fun OmniScreen(web: OmniWeb, onOpenEvent: (String) -> Unit) {
    val activity = androidx.compose.ui.platform.LocalContext.current as Activity
    var showSettings by remember { mutableStateOf(false) }
    var exportAsk by remember { mutableStateOf(false) }
    val popup = web.popup.value
    val url = web.currentUrl.value

    BackHandler(enabled = popup != null || web.canGoBack.value) { web.goBack() }

    val eventId = web.ids.value.events.firstOrNull { it.src == "halaman ini" }?.id

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ web.goBack() }, enabled = popup != null || web.canGoBack.value) { Icon(Icons.Filled.ArrowBack, "Kembali") }
            IconButton({ web.reload() }) { Icon(Icons.Filled.Refresh, "Muat ulang") }
            IconButton({ web.loadUrl(OMNI_HOME) }) { Icon(Icons.Filled.Home, "Beranda") }
            Spacer(Modifier.weight(1f))
            TextButton({ openCustomTab(activity, url) }) { Text("Chrome") }
            IconButton({ showSettings = true }) { Icon(Icons.Filled.Settings, "Pengaturan") }
        }
        if (web.progress.intValue in 1..99) LinearProgressIndicator(progress = { web.progress.intValue / 100f }, modifier = Modifier.fillMaxWidth())

        if (web.loginBlocked.value) {
            Card(Modifier.fillMaxWidth().padding(8.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Google menolak login di dalam aplikasi.", style = MaterialTheme.typography.titleSmall)
                    Row {
                        if (!web.compatLogin.value) TextButton({ web.setCompat(true) }) { Text("Aktifkan mode kompatibel") }
                        TextButton({ openCustomTab(activity, OMNI_HOME) }) { Text("Login lewat Chrome") }
                        TextButton({ web.loginBlocked.value = false }) { Text("Tutup") }
                    }
                }
            }
        }

        if (eventId != null) {
            AssistChip(
                onClick = { onOpenEvent(eventId) },
                label = { Text("Lihat statistik event #$eventId di Tools") },
                modifier = Modifier.padding(horizontal = 8.dp)
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(factory = { web.detach() }, modifier = Modifier.fillMaxSize())
            if (popup != null) {
                Column(Modifier.fillMaxSize().padding(top = 0.dp), verticalArrangement = Arrangement.Top) {
                    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("  Jendela login", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            IconButton({ web.closePopup() }) { Icon(Icons.Filled.Close, "Tutup") }
                        }
                    }
                    AndroidView(
                        factory = { (popup.parent as? ViewGroup)?.removeView(popup); popup },
                        modifier = Modifier.fillMaxWidth().weight(1f)
                    )
                }
            }
        }
    }

    val importing = web.importText.value != null
    if (exportAsk || importing) {
        PassphraseDialog(
            title = if (importing) "Passphrase file sesi" else "Buat passphrase untuk enkripsi",
            minLen = if (importing) 1 else 4,
            onDismiss = { exportAsk = false; web.importText.value = null }
        ) { p ->
            if (importing) web.importSession(p)?.let { web.toast(it) } else { web.exportSession(p); exportAsk = false }
        }
    }

    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            confirmButton = { TextButton({ showSettings = false }) { Text("Selesai") } },
            title = { Text("Pengaturan Omnidex") },
            text = {
                Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Mode kompatibel login Google")
                            Text(
                                "Membuat WebView tampil seperti Chrome supaya Google mengizinkan login. " +
                                    "Bukan fitur resmi Google; bisa berhenti bekerja sewaktu-waktu.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Switch(web.compatLogin.value, { web.setCompat(it) })
                    }
                    Text("Aplikasi", style = MaterialTheme.typography.titleSmall)
                    var repoText by remember { mutableStateOf(Updater.repo(activity)) }
                    OutlinedTextField(repoText, { repoText = it; Updater.setRepo(activity, it) }, singleLine = true,
                        label = { Text("Repo GitHub (pemilik/nama)") }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton({ showSettings = false; Updater.check(activity, manual = true) }, Modifier.fillMaxWidth()) {
                        Text("Cek update (versi ${Updater.currentVersion(activity)})")
                    }
                    Text("Sesi login", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Cookie WebView hilang saat aplikasi di-uninstall. Simpan sesi ke file terenkripsi, lalu pulihkan setelah install ulang. " +
                            "Terbaik-usaha: bila situs menyimpan token di tempat lain, mungkin perlu login ulang.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton({ exportAsk = true; showSettings = false }, Modifier.fillMaxWidth()) { Text("Simpan sesi login ke file…") }
                    OutlinedButton({ web.pickSessionFile(); showSettings = false }, Modifier.fillMaxWidth()) { Text("Pulihkan sesi dari file…") }
                    OutlinedButton({ web.clearSession(); showSettings = false }, Modifier.fillMaxWidth()) {
                        Text("Logout / hapus cookie")
                    }
                }
            }
        )
    }
}


/** Button + dialog to pick Player / Event IDs detected from the Omnidex WebView. */
@Composable
fun OmniIdButton(omni: OmniWeb, showPlayers: Boolean, onPlayer: (String) -> Unit, onEvent: (String) -> Unit) {
    var found by remember { mutableStateOf<OmniIds?>(null) }
    OutlinedButton({ omni.scanIds { found = it } }, Modifier.fillMaxWidth()) { Text("Ambil ID dari Omnidex") }
    found?.let { f ->
        AlertDialog(
            onDismissRequest = { found = null },
            title = { Text("ID dari tab Omnidex") },
            confirmButton = { TextButton({ found = null }) { Text("Selesai") } },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val none = f.events.isEmpty() && (!showPlayers || f.players.isEmpty())
                    if (none) Text("Belum ada ID ditemukan. Buka halaman profil atau event di tab Omnidex (dan login), lalu coba lagi.")
                    if (showPlayers && f.players.isNotEmpty()) {
                        Text("Player ID", style = MaterialTheme.typography.titleSmall)
                        f.players.forEach { c ->
                            TextButton({ onPlayer(c.id) }, Modifier.fillMaxWidth()) { Text("#${c.id}  (${c.src})") }
                        }
                    }
                    if (f.events.isNotEmpty()) {
                        Text("Event ID", style = MaterialTheme.typography.titleSmall)
                        f.events.forEach { c ->
                            TextButton({ onEvent(c.id) }, Modifier.fillMaxWidth()) { Text("#${c.id}  (${c.src})") }
                        }
                    }
                }
            }
        )
    }
}


@Composable
fun PassphraseDialog(title: String, minLen: Int, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            OutlinedTextField(v, { v = it }, singleLine = true, label = { Text("Passphrase") },
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
        },
        confirmButton = { TextButton({ if (v.length >= minLen) onOk(v) }, enabled = v.length >= minLen) { Text("OK") } },
        dismissButton = { TextButton(onDismiss) { Text("Batal") } }
    )
}
