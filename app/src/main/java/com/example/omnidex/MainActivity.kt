package com.example.omnidex

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.haze
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import android.webkit.WebChromeClient

class MainActivity : ComponentActivity() {
    private lateinit var omni: OmniWeb

    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        omni.fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res.resultCode, res.data))
        omni.fileCb = null
    }
    private val createDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) omni.writeExport(uri)
    }
    private val openDoc = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) omni.readImport(uri)
    }
    private val locationPerm = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        omni.onLocationResult(res.values.any { it })
    }

    private fun crashFile() = java.io.File(filesDir, "last_crash.txt")

    /** Saves any uncaught exception to a file so it can be shown (and copied) on the next launch. */
    private fun installCrashLogger() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { crashFile().writeText("Thread: ${t.name}\n" + android.util.Log.getStackTraceString(e)) } catch (_: Throwable) {}
            prev?.uncaughtException(t, e)
        }
    }

    private fun showCrashScreen(text: String) {
        val tv = android.widget.TextView(this).apply {
            this.text = text; textSize = 11f; setTextIsSelectable(true)
            setTextColor(android.graphics.Color.WHITE); setPadding(32, 32, 32, 32)
        }
        val scroll = android.widget.ScrollView(this).apply { addView(tv) }
        val copy = android.widget.Button(this).apply {
            this.text = "Copy"
            setOnClickListener {
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("crash", text))
                android.widget.Toast.makeText(context, "Copied", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        val cont = android.widget.Button(this).apply {
            this.text = "Dismiss & restart"
            setOnClickListener { crashFile().delete(); recreate() }
        }
        val buttons = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            addView(copy, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            addView(cont, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
        }
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(android.graphics.Color.parseColor("#0B1220"))
            setPadding(0, 96, 0, 48)
            addView(android.widget.TextView(context).apply {
                this.text = "Omnidex crashed last time. Tap Copy and send this to Claude:"
                setTextColor(android.graphics.Color.YELLOW); setPadding(32, 0, 32, 16)
            })
            addView(scroll, android.widget.LinearLayout.LayoutParams(-1, 0, 1f))
            addView(buttons)
        }
        setContentView(root)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLogger()
        val prevCrash = crashFile().takeIf { it.exists() }?.readText()
        if (prevCrash != null) { showCrashScreen(prevCrash); return }
        // edge-to-edge: the gradient runs under the (transparent) system bars
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false; isAppearanceLightNavigationBars = false
        }
        ThumbCache.init(applicationContext)
        Lang.init(applicationContext)
        omni = OmniWeb(
            this,
            pickFile = { intent -> filePicker.launch(intent); true },
            requestLocation = {
                locationPerm.launch(arrayOf(
                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION
                ))
            },
            createDoc = { name -> createDoc.launch(name) },
            openDoc = { openDoc.launch(arrayOf("*/*")) }
        )
        setContent {
            MaterialTheme(colorScheme = GlassColors) {
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.LocalIndication provides BounceIndication) { App(omni) }
            }
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        val data = i?.data ?: return
        if (data.host == "omni.gatcg.com") omni.loadUrl(data.toString())
    }

    override fun onPause() { super.onPause(); if (::omni.isInitialized) omni.onPause() }
    override fun onResume() { super.onResume(); if (::omni.isInitialized) omni.onResume() }
    override fun onDestroy() { if (::omni.isInitialized) omni.destroy(); super.onDestroy() }
}

@Composable
fun App(omni: OmniWeb) {
    val TAB_OMNI = 0; val TAB_CARDS = 1; val TAB_TOOLS = 2; val TAB_LIFE = 3; val TAB_RULES = 4; val TAB_SETTINGS = 5
    var tab by remember { mutableIntStateOf(TAB_OMNI) }
    var pendingEvent by remember { mutableStateOf<String?>(null) }

    // keep the screen on while the life counter is visible
    val activity = androidx.compose.ui.platform.LocalContext.current as android.app.Activity
    // Life tab = fullscreen: hide status/navigation bars (swipe from the edge to peek), keep the screen on
    DisposableEffect(tab) {
        val w = activity.window
        val ctl = androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
        if (tab == TAB_LIFE) {
            w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (android.os.Build.VERSION.SDK_INT >= 28)
                w.attributes = w.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
            ctl.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            ctl.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }

    UpdateDialogs()
    LaunchedEffect(Unit) { Updater.autoCheck(activity) }

    // content scrolls UNDER the floating nav, which blurs whatever is behind it (haze)
    val hazeState = remember { HazeState() }
    val navInset = androidx.compose.foundation.layout.WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomInset = if (tab == TAB_LIFE) 0.dp else 84.dp + navInset
    val navItems = listOf(
        NavItem("Omnidex", Icons.Filled.Home), NavItem("Cards", Icons.Filled.Search), NavItem("Tools", Icons.Filled.Person),
        NavItem("Life", Icons.Filled.Favorite), NavItem("Rules", Icons.Filled.Info), NavItem("Settings", Icons.Filled.Settings)
    )
    Box(Modifier.fillMaxSize()) {
        GlassBackground(Modifier.fillMaxSize().haze(state = hazeState)) {
            CompositionLocalProvider(LocalBottomInset provides bottomInset) {
                Box(Modifier.fillMaxSize().imePadding()) {
                    when (tab) {
                        TAB_OMNI -> OmniScreen(omni) { id -> pendingEvent = id; tab = TAB_TOOLS }
                        TAB_CARDS -> CardsScreen()
                        TAB_TOOLS -> ToolsScreen(omni, pendingEvent) { pendingEvent = null }
                        TAB_LIFE -> LifeScreen(onExit = { tab = TAB_OMNI })
                        TAB_RULES -> RulesScreen()
                        else -> SettingsScreen(omni)
                    }
                }
            }
        }
        if (tab != TAB_LIFE) {
            GlassNavBar(navItems.map { NavItem(Lang.t(it.label), it.icon) }, tab, hazeState, Modifier.align(Alignment.BottomCenter)) { tab = it }
        }
    }
}

/** The original native features: Profile, Events, Deck validator. */
@Composable
fun ToolsScreen(omni: OmniWeb, pendingEvent: String?, onEventConsumed: () -> Unit) {
    var sub by remember { mutableIntStateOf(if (pendingEvent != null) 1 else 0) }
    LaunchedEffect(pendingEvent) { if (pendingEvent != null) sub = 1 }
    Column(Modifier.statusBarsPadding()) {
        TabRow(selectedTabIndex = sub, containerColor = Color.Transparent) {
            listOf("Profile", "Event", "Validator").forEachIndexed { i, t -> Tab(sub == i, { sub = i }, text = { Text(t) }) }
        }
        Box(Modifier.padding(12.dp)) {
            when (sub) {
                0 -> ProfileScreen(omni)
                1 -> EventScreen(omni, pendingEvent, onEventConsumed)
                else -> ValidatorScreen()
            }
        }
    }
}
