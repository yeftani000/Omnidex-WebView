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
import androidx.compose.ui.Modifier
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
        ThumbCache.init(applicationContext)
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
        val scheme = darkColorScheme(
            primary = Color(0xFFE8B84A), background = Color(0xFF0B1220), surface = Color(0xFF141C2E),
            surfaceVariant = Color(0xFF141C2E), onBackground = Color(0xFFE6E8EE), onSurface = Color(0xFFE6E8EE),
            onPrimary = Color(0xFF0B1220), secondaryContainer = Color(0xFF26324D)
        )
        setContent { MaterialTheme(colorScheme = scheme) { App(omni) } }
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

    override fun onPause() { super.onPause(); omni.onPause() }
    override fun onResume() { super.onResume(); omni.onResume() }
    override fun onDestroy() { omni.destroy(); super.onDestroy() }
}

@Composable
fun App(omni: OmniWeb) {
    val TAB_OMNI = 0; val TAB_CARDS = 1; val TAB_TOOLS = 2; val TAB_LIFE = 3; val TAB_RULES = 4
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

    Scaffold(containerColor = MaterialTheme.colorScheme.background, bottomBar = {
        if (tab != TAB_LIFE) NavigationBar {
            NavigationBarItem(tab == TAB_OMNI, { tab = TAB_OMNI }, { Icon(Icons.Filled.Home, null) }, label = { Text("Omnidex") })
            NavigationBarItem(tab == TAB_CARDS, { tab = TAB_CARDS }, { Icon(Icons.Filled.Search, null) }, label = { Text("Kartu") })
            NavigationBarItem(tab == TAB_TOOLS, { tab = TAB_TOOLS }, { Icon(Icons.Filled.Person, null) }, label = { Text("Tools") })
            NavigationBarItem(tab == TAB_LIFE, { tab = TAB_LIFE }, { Icon(Icons.Filled.Favorite, null) }, label = { Text("Life") })
            NavigationBarItem(tab == TAB_RULES, { tab = TAB_RULES }, { Icon(Icons.Filled.Info, null) }, label = { Text("Rules") })
        }
    }) { pad ->
        Box(Modifier.padding(pad)) {
            when (tab) {
                TAB_OMNI -> OmniScreen(omni) { id -> pendingEvent = id; tab = TAB_TOOLS }
                TAB_CARDS -> CardsScreen()
                TAB_TOOLS -> ToolsScreen(omni, pendingEvent) { pendingEvent = null }
                TAB_LIFE -> LifeScreen(onExit = { tab = TAB_OMNI })
                else -> RulesScreen()
            }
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
            listOf("Profil", "Event", "Validator").forEachIndexed { i, t -> Tab(sub == i, { sub = i }, text = { Text(t) }) }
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
