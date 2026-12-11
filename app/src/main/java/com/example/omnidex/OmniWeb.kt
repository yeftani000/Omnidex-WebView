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

class OmniWeb(
    private val activity: Activity,
    private val pickFile: (Intent) -> Boolean,
    private val requestLocation: () -> Unit,
) {
    private val prefs = activity.getSharedPreferences("omnidex", 0)
    private val main = Handler(Looper.getMainLooper())

    val currentUrl = mutableStateOf(OMNI_HOME)
    val progress = mutableIntStateOf(0)
    val canGoBack = mutableStateOf(false)
    val popup = mutableStateOf<WebView?>(null)
    val loginBlocked = mutableStateOf(false)
    val compatLogin = mutableStateOf(prefs.getBoolean("compat_login", true))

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
                if (!isPopup) canGoBack.value = view.canGoBack()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (!isPopup) { currentUrl.value = url; canGoBack.value = view.canGoBack() }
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
    val popup = web.popup.value
    val url = web.currentUrl.value

    BackHandler(enabled = popup != null || web.canGoBack.value) { web.goBack() }

    val eventId = remember(url) { Regex("""omni\.gatcg\.com/events?/(\d+)""").find(url)?.groupValues?.get(1) }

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

    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            confirmButton = { TextButton({ showSettings = false }) { Text("Selesai") } },
            title = { Text("Pengaturan Omnidex") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                    OutlinedButton({ web.clearSession(); showSettings = false }, Modifier.fillMaxWidth()) {
                        Text("Logout / hapus cookie")
                    }
                }
            }
        )
    }
}
