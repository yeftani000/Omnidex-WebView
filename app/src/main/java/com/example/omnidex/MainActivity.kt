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
import androidx.compose.foundation.background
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // temporary crash reporter: save the stack trace, show it on the next launch
        val crashFile = java.io.File(filesDir, "crash.txt")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { crashFile.writeText(android.util.Log.getStackTraceString(e)) }
            previous?.uncaughtException(t, e)
        }
        if (crashFile.exists()) {
            val trace = crashFile.readText()
            crashFile.delete()
            val view = android.widget.TextView(this).apply {
                text = trace
                setTextIsSelectable(true)
                setPadding(32, 96, 32, 96)
            }
            setContentView(android.widget.ScrollView(this).apply { addView(view) })
            return
        }
        // edge-to-edge: the gradient runs under the (transparent) system bars
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false; isAppearanceLightNavigationBars = false
        }
        ThumbCache.init(applicationContext)
        Api.cacheDir = java.io.File(cacheDir, "api").apply { mkdirs() }
        Lang.init(applicationContext)
        UiPrefs.init(applicationContext)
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
                // Surface supplies the light content colour; without it Text/Icon default to black on the dark glass
                Surface(Modifier.fillMaxSize(), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
                    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.LocalIndication provides BounceIndication) { App(omni) }
                }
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
        if (!::omni.isInitialized) return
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
    val tablet = isTablet()
    val ctxPrefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("omnidex", 0)
    var lifeLock by remember { mutableStateOf(ctxPrefs.getBoolean("life_lock", true)) }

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

    // calculator: lock the rotation (phone -> portrait, tablet -> whatever orientation it is in now)
    DisposableEffect(tab, lifeLock) {
        if (tab == TAB_LIFE && lifeLock) {
            activity.requestedOrientation = if (tablet) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED
                else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        onDispose { activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }

    UpdateDialogs()
    LaunchedEffect(Unit) { Updater.autoCheck(activity) }

    // content scrolls UNDER the floating nav, which blurs whatever is behind it (haze)
    val hazeState = remember { HazeState() }
    val navInset = androidx.compose.foundation.layout.WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val showNav = tab != TAB_LIFE
    val bottomInset = if (!showNav) 0.dp else if (tablet) 8.dp + navInset else 84.dp + navInset
    val navItems = listOf(
        NavItem("Omnidex", Icons.Filled.Home), NavItem("Cards", Icons.Filled.Search), NavItem("Tools", Icons.Filled.Person),
        NavItem("Life", Icons.Filled.Favorite), NavItem("Rules", Icons.Filled.Info), NavItem("Settings", Icons.Filled.Settings)
    )
    val navLabeled = navItems.map { NavItem(Lang.t(it.label), it.icon) }
    Box(Modifier.fillMaxSize()) {
        GlassBackground(Modifier.fillMaxSize().haze(state = hazeState)) {
            CompositionLocalProvider(LocalBottomInset provides bottomInset) {
                Row(Modifier.fillMaxSize()) {
                    val railRight = UiPrefs.railRight.value
                    if (tablet && showNav && !railRight) GlassNavRail(navLabeled, tab, false, Modifier.align(Alignment.CenterVertically)) { tab = it }
                    Box(Modifier.weight(1f).fillMaxHeight().imePadding()) {
                        when (tab) {
                            TAB_OMNI -> OmniScreen(omni) { id -> pendingEvent = id; tab = TAB_TOOLS }
                            TAB_CARDS -> CardsScreen()
                            TAB_TOOLS -> ToolsScreen(omni, pendingEvent) { pendingEvent = null }
                            TAB_LIFE -> LifeScreen(onExit = { tab = TAB_OMNI }, locked = lifeLock,
                                onToggleLock = { lifeLock = !lifeLock; ctxPrefs.edit().putBoolean("life_lock", lifeLock).apply() })
                            TAB_RULES -> RulesScreen()
                            else -> Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
                                Box(Modifier.widthIn(max = 640.dp).fillMaxHeight()) { SettingsScreen(omni) }
                            }
                        }
                    }
                    if (tablet && showNav && railRight) GlassNavRail(navLabeled, tab, true, Modifier.align(Alignment.CenterVertically)) { tab = it }
                }
            }
        }
        if (showNav && !tablet) {
            // soft dark fade so scrolling text never collides with the system navigation buttons
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(navInset + 44.dp)
                .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color(0xD90B1220)))))
            GlassNavBar(navLabeled, tab, hazeState, Modifier.align(Alignment.BottomCenter)) { tab = it }
        }
    }
}

/** The original native features: Profile, Events, Deck validator. */
@Composable
fun ToolsScreen(omni: OmniWeb, pendingEvent: String?, onEventConsumed: () -> Unit) {
    var sub by remember { mutableIntStateOf(if (pendingEvent != null) 1 else 0) }
    LaunchedEffect(pendingEvent) { if (pendingEvent != null) sub = 1 }
    // the deck builder uses two panes on wide screens, so it gets more width than the other tools
    Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = if (sub == 2) 1200.dp else 720.dp).fillMaxHeight().statusBarsPadding()) {
            TabRow(selectedTabIndex = sub, containerColor = Color.Transparent) {
                listOf("Profile", "Event", "Deck builder").forEachIndexed { i, t -> Tab(sub == i, { sub = i }, text = { Text(t, maxLines = 1) }) }
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(12.dp)) {
                when (sub) {
                    0 -> ProfileScreen(omni)
                    1 -> EventScreen(omni, pendingEvent, onEventConsumed)
                    else -> DeckBuilderScreen()   // includes validation
                }
            }
        }
    }
}
