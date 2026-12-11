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
    var tab by remember { mutableIntStateOf(0) }
    var pendingEvent by remember { mutableStateOf<String?>(null) }

    // keep the screen on while the life counter is visible
    val activity = androidx.compose.ui.platform.LocalContext.current as android.app.Activity
    DisposableEffect(tab) {
        if (tab == 2) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background, bottomBar = {
        NavigationBar {
            NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Filled.Home, null) }, label = { Text("Omnidex") })
            NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Filled.Person, null) }, label = { Text("Tools") })
            NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Filled.Favorite, null) }, label = { Text("Life") })
            NavigationBarItem(tab == 3, { tab = 3 }, { Icon(Icons.Filled.Info, null) }, label = { Text("Rules") })
        }
    }) { pad ->
        Box(Modifier.padding(pad)) {
            when (tab) {
                0 -> OmniScreen(omni) { id -> pendingEvent = id; tab = 1 }
                1 -> ToolsScreen(omni, pendingEvent) { pendingEvent = null }
                2 -> LifeScreen()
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
