package com.example.omnidex

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

fun emblemColor(e: String) = when (e) {
    "bronze" -> Color(0xFFCD7F32); "silver" -> Color(0xFFC0C6D0); "gold" -> Color(0xFFE8B84A)
    "platinum" -> Color(0xFF5FD1C8); "diamond" -> Color(0xFF6FB6FF); "demigod" -> Color(0xFFB58CFF)
    "ascendant" -> Color(0xFFFF6B8A); else -> Color(0xFF8A8F9C)
}

@Composable
fun Badge(emblem: String, dp: Dp) {
    val c = emblemColor(emblem)
    Canvas(Modifier.size(dp)) {
        val cx = this.size.width / 2; val cy = this.size.height / 2; val r = this.size.minDimension / 2
        fun hex(rad: Float) = Path().apply {
            for (i in 0..5) {
                val a = Math.toRadians(60.0 * i - 90.0)
                val x = cx + rad * cos(a).toFloat(); val y = cy + rad * sin(a).toFloat()
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }
        drawPath(hex(r), c)
        drawPath(hex(r * 0.7f), Color.Black.copy(alpha = 0.3f))
        drawPath(hex(r * 0.35f), c)
    }
}

class EventData(
    val event: JSONObject, val players: JSONArray, val standings: JSONObject?,
    val pairings: JSONObject?, val decks: JSONArray?
)

@Composable
fun ProfileScreen(omni: OmniWeb) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("omnidex", 0) }
    val scope = rememberCoroutineScope()
    var pid by remember { mutableStateOf(prefs.getString("pid", "") ?: "") }
    var eid by remember { mutableStateOf(prefs.getString("eid", "") ?: "") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var player by remember { mutableStateOf<JSONObject?>(null) }
    var season by remember { mutableStateOf<JSONObject?>(null) }

    fun load() {
        val p = pid.trim().toIntOrNull()
        val e = eid.trim()
        if (p == null || e.isEmpty()) { error = "Enter Player ID and Event ID"; return }
        scope.launch {
            loading = true; error = null; player = null
            try {
                val (ev, pl) = coroutineScope {
                    val a = async { Api.obj("/events/$e") }
                    val b = async { Api.arr("/events/$e/players") }
                    a.await() to b.await()
                }
                player = pl.objs().firstOrNull { it.getInt("id") == p } ?: throw Exception("Player #$p is not in this event")
                season = ev.optJSONObject("season")
                prefs.edit().putString("pid", pid.trim()).putString("eid", e).apply()
            } catch (ex: Exception) { error = ex.message ?: "Error" }
            loading = false
        }
    }
    LaunchedEffect(Unit) { if (pid.isNotEmpty() && eid.isNotEmpty()) load() }
    // auto-fill empty fields with IDs detected from the Omnidex WebView
    val seen = omni.ids.value
    LaunchedEffect(seen.lastPlayer, seen.lastEvent) {
        if (pid.isBlank()) seen.lastPlayer?.let { pid = it }
        if (eid.isBlank()) seen.lastEvent?.let { eid = it }
    }

    LazyColumn(contentPadding = PaddingValues(bottom = LocalBottomInset.current), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(pid, { pid = it }, Modifier.weight(1f), label = { Text("Player ID") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(eid, { eid = it }, Modifier.weight(1f), label = { Text("Event ID") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
            OmniIdButton(omni, true, { pid = it }, { eid = it })
            Button({ load() }, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Load profile") }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        player?.let { p ->
            val sc = p.getJSONObject("scores")
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Badge(p.optString("emblem", "unranked"), 56.dp)
                    Column {
                        Text("${p.getString("username")} #${p.getInt("id")}", style = MaterialTheme.typography.titleLarge)
                        Text("${p.optString("country")} • ${sc.getJSONObject("cp").optDouble("value").roundToInt()} CP • Rank ${sc.getJSONObject("cp").optInt("rank")}",
                            color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            season?.let { item { SeasonBanner(it) } }
            item { ScoreCard("VP", sc.getJSONObject("vp")) }
            item { ScoreCard("Elo", sc.getJSONObject("elo")) }
            item { ScoreCard("EP", sc.getJSONObject("ep")) }
            item { ScoreCard("CP", sc.getJSONObject("cp")) }
            item {
                Text("The scores above are the season scores from that event. Other stats (events attended, matches won, NQP) are not in the public API yet.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
        }
    }
}

@Composable
fun ScoreCard(label: String, s: JSONObject) {
    val emblem = s.optString("emblem", "unranked")
    val color = emblemColor(emblem)
    val ch = s.optDouble("change", 0.0).roundToInt()
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), border = BorderStroke(1.5.dp, color)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, style = MaterialTheme.typography.headlineMedium)
            Badge(emblem, 96.dp)
            Text("${emblem.replaceFirstChar { it.uppercase() }} — ${s.optDouble("value").roundToInt()} $label", fontWeight = FontWeight.Medium, color = color)
            Text("Rank ${s.optInt("rank")} • Country #${s.optInt("countryRank")}", style = MaterialTheme.typography.bodySmall)
            if (s.has("peak")) Text("Peak: ${s.optDouble("peak").roundToInt()}", style = MaterialTheme.typography.bodySmall)
            if (ch != 0) Text("Change: ${if (ch > 0) "+" else ""}$ch", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun SeasonBanner(s: JSONObject) {
    val f = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
    val start = runCatching { f.parse(s.getString("dateStart").take(10))!!.time }.getOrNull()
    val end = runCatching { f.parse(s.getString("dateEnd").take(10))!!.time }.getOrNull()
    val now = System.currentTimeMillis()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(s.optString("name"), style = MaterialTheme.typography.titleMedium)
            if (start != null && end != null && end > start) {
                val days = ((end - now) / 86_400_000L).coerceAtLeast(0)
                Text(if (now > end) "Season ended" else "Ends in $days days")
                LinearProgressIndicator(progress = { ((now - start).toFloat() / (end - start)).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
fun EventScreen(omni: OmniWeb, initialId: String? = null, onConsumed: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    var id by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var data by remember { mutableStateOf<EventData?>(null) }
    var sub by remember { mutableIntStateOf(0) }

    fun load(target: String = id) {
        val eid = target.trim()
        if (eid.isEmpty()) return
        scope.launch {
            loading = true; error = null; data = null
            try {
                data = coroutineScope {
                    val ev = async { Api.obj("/events/$eid") }
                    val pl = async { Api.arr("/events/$eid/players") }
                    val st = async { runCatching { Api.obj("/events/$eid/standings") }.getOrNull() }
                    val pa = async { runCatching { Api.obj("/events/$eid/pairings") }.getOrNull() }
                    val dk = async { runCatching { Api.arr("/events/$eid/decklists") }.getOrNull() }
                    EventData(ev.await(), pl.await(), st.await(), pa.await(), dk.await())
                }
            } catch (e: Exception) { error = e.message ?: "Error" }
            loading = false
        }
    }

    LaunchedEffect(initialId) {
        if (!initialId.isNullOrBlank()) { id = initialId; load(initialId); onConsumed() }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(id, { id = it }, Modifier.weight(1f), label = { Text("Event ID") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            Button({ load() }, Modifier.align(Alignment.CenterVertically)) { Text("Search") }
        }
        OmniIdButton(omni, false, {}, { id = it; load(it) })
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        data?.let { d ->
            val names = d.players.objs().associate { it.getInt("id") to it.getString("username") }
            ScrollableTabRow(sub, edgePadding = 0.dp) {
                listOf("Info", "Players", "Leaderboard", "Standings", "Pairings", "Deck").forEachIndexed { i, t ->
                    Tab(sub == i, { sub = i }, text = { Text(t) })
                }
            }
            LazyColumn(contentPadding = PaddingValues(bottom = LocalBottomInset.current), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when (sub) {
                    0 -> item { InfoCard(d.event) }
                    1 -> items(d.players.objs()) { p ->
                        val e = p.getJSONObject("scores").getJSONObject("elo")
                        Row {
                            Text("${p.getString("username")} (${p.getString("country")})", Modifier.weight(1f))
                            Text("Elo ${e.optDouble("value").roundToInt()}  #${p.opt("finalPlacement") ?: "-"}")
                        }
                    }
                    2 -> items(d.players.objs().sortedBy { p ->
                        p.getJSONObject("scores").getJSONObject("cp").optInt("rank").takeIf { it > 0 } ?: Int.MAX_VALUE
                    }) { p ->
                        val cp = p.getJSONObject("scores").getJSONObject("cp")
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Badge(cp.optString("emblem", "unranked"), 28.dp)
                            Text("#${cp.optInt("rank")}  ${p.getString("username")}", Modifier.weight(1f))
                            Text("${cp.optDouble("value").roundToInt()} CP")
                        }
                    }
                    3 -> {
                        val s = d.standings?.getJSONArray("standings")?.objs()?.sortedByDescending { it.optDouble("statsScore") }
                        if (s == null) item { Text("Standings not available.") }
                        else items(s.withIndex().toList()) { (i, o) ->
                            val n = names[o.optInt("id", -1)] ?: o.optString("name", "?")
                            Text("${i + 1}. $n — ${o.optInt("statsWins")}-${o.optInt("statsLosses")}-${o.optInt("statsTies")} (${o.optInt("statsScore")} pts)")
                        }
                    }
                    4 -> {
                        val ps = d.pairings?.getJSONArray("pairings")?.objs()
                        if (ps == null) item { Text("Pairings not available.") }
                        else {
                            item { Text("Round ${d.pairings?.optJSONObject("round")?.optInt("id") ?: "-"}", style = MaterialTheme.typography.titleSmall) }
                            items(ps) { m ->
                                Text(m.getJSONArray("pairing").objs().joinToString("  vs  ") {
                                    "${names[it.getInt("id")] ?: it.getInt("id")} (${it.optInt("score")})"
                                } + "  [${m.getString("status")}]")
                            }
                        }
                    }
                    else -> {
                        val ds = d.decks?.objs()
                        if (ds.isNullOrEmpty()) item { Text("Decklist not available yet.") }
                        else items(ds) { DeckCard(names[it.getInt("player")] ?: "#${it.getInt("player")}", it.getJSONObject("decklist")) }
                    }
                }
            }
        }
    }
}

@Composable
fun InfoCard(e: JSONObject) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(e.getString("name"), style = MaterialTheme.typography.titleLarge)
        Text("Date: ${e.optString("date")}")
        Text("Format: ${e.optString("format")} • ${e.optString("type")}")
        Text("Category: ${e.optString("category")} • ${e.optString("setting")}")
        Text("Status: ${e.optString("status")}")
        Text("Host: ${e.optJSONObject("host")?.optString("name") ?: "-"}")
        Text("Players: ${e.optJSONArray("players")?.length() ?: 0}")
        val desc = e.optString("description")
        if (desc.isNotBlank()) Text(desc)
    }
}

@Composable
fun DeckCard(name: String, dl: JSONObject) {
    var open by remember { mutableStateOf(false) }
    fun fmt(k: String) = dl.getJSONArray(k).objs().joinToString("\n") { "${it.getInt("quantity")}x ${it.getString("card")}" }
    ElevatedCard(Modifier.fillMaxWidth().clickable { open = !open }) {
        Column(Modifier.padding(12.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text("Material: " + dl.getJSONArray("material").objs().joinToString { it.getString("card") })
            if (open) {
                Text("\nMain:\n${fmt("main")}")
                if (dl.getJSONArray("sideboard").length() > 0) Text("\nSideboard:\n${fmt("sideboard")}")
            } else Text("Tap to view the deck", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun ValidatorScreen() {
    val scope = rememberCoroutineScope()
    var raw by remember { mutableStateOf("# main\n4 Example Card\n\n# material\n1 Example Champion") }
    var format by remember { mutableStateOf("STANDARD") }
    var result by remember { mutableStateOf("") }
    Column(Modifier.padding(bottom = LocalBottomInset.current), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("STANDARD", "DRAFT", "PANTHEON").forEach { FilterChip(format == it, { format = it }, { Text(it) }) }
        }
        OutlinedTextField(raw, { raw = it }, Modifier.fillMaxWidth().weight(1f), label = { Text("Decklist (# main, # material, ...)") })
        Button({
            scope.launch {
                result = try {
                    val r = Api.validate(raw, format)
                    if (r.getBoolean("valid")) "✅ Valid" else "❌ Invalid:\n" + r.getJSONArray("errors").objs().joinToString("\n") {
                        "${it.getString("code")} [${it.optString("deck")}] ${it.optString("card")} ${it.optString("message")}".trim()
                    }
                } catch (e: Exception) { e.message ?: "Error" }
            }
        }) { Text("Validate") }
        Text(result)
    }
}
