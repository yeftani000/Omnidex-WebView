package com.example.omnidex

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

/**
 * Grand Archive champion tracker.
 * Rules basis (Comprehensive Rules, "Parts of a Card - Stats" and "Ending the Game"):
 *  - a champion's damage is cumulative, tracked with damage counters
 *  - Life is the printed stat of the TOP champion card of the lineage (leveling changes it, damage counters stay)
 *  - a player loses when their champion dies (damage >= life)
 */
data class Champ(
    val name: String,
    val life: Int = 20,
    val damage: Int = 0,
    val level: Int = 0,
    val enlighten: Int = 0,
) {
    val remaining get() = life - damage
    val dead get() = life > 0 && damage >= life
}

data class LogEntry(val player: Int, val text: String, val before: Champ)

private val PLAYER_COLORS = listOf(0xFF6FB6FF, 0xFFE8B84A, 0xFFFF6B8A, 0xFF5FD1C8)

class LifeState(private val ctx: android.content.Context) {
    private val prefs = ctx.getSharedPreferences("omnidex", 0)
    val players = mutableStateListOf<Champ>()
    val log = mutableStateListOf<LogEntry>()

    init {
        val raw = prefs.getString("life_state", null)
        if (raw != null) runCatching {
            JSONArray(raw).objs().forEach {
                players += Champ(it.getString("name"), it.getInt("life"), it.getInt("damage"), it.getInt("level"), it.getInt("enlighten"))
            }
        }
        if (players.isEmpty()) resetPlayers(2)
    }

    private fun save() {
        val a = JSONArray()
        players.forEach { a.put(JSONObject().put("name", it.name).put("life", it.life).put("damage", it.damage).put("level", it.level).put("enlighten", it.enlighten)) }
        prefs.edit().putString("life_state", a.toString()).apply()
    }

    fun resetPlayers(n: Int) {
        val old = players.toList()
        players.clear(); log.clear()
        repeat(n) { i -> players += Champ(old.getOrNull(i)?.name ?: "Player ${i + 1}", old.getOrNull(i)?.life ?: 20) }
        save()
    }

    /** New game: keep names + life stats of the starting champion, clear damage / level / counters. */
    fun newGame() {
        val old = players.toList()
        players.clear(); log.clear()
        old.forEach { players += Champ(it.name, it.life) }
        save()
    }

    fun update(i: Int, text: String, f: (Champ) -> Champ) {
        val before = players[i]
        val after = f(before)
        if (after == before) return
        log.add(0, LogEntry(i, text, before))
        if (log.size > 200) log.removeAt(log.size - 1)
        players[i] = after
        save()
    }

    fun undo() {
        val e = log.firstOrNull() ?: return
        players[e.player] = e.before
        log.removeAt(0)
        save()
    }
}

@Composable
fun LifeScreen() {
    val ctx = LocalContext.current
    val state = remember { LifeState(ctx) }
    var showTools by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var confirmNew by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(2, 3, 4).forEach { n ->
                FilterChip(state.players.size == n, { if (state.players.size != n) state.resetPlayers(n) }, { Text("$n P") })
            }
            Spacer(Modifier.weight(1f))
            IconButton({ state.undo() }, enabled = state.log.isNotEmpty()) { Icon(Icons.Filled.ArrowBack, "Undo") }
            IconButton({ showLog = true }) { Icon(Icons.Filled.List, "Riwayat") }
            IconButton({ showTools = true }) { Icon(Icons.Filled.Star, "Dadu / koin") }
            IconButton({ confirmNew = true }) { Icon(Icons.Filled.Delete, "Game baru") }
        }

        if (state.players.size == 2) {
            Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PlayerPanel(state, 0, Modifier.weight(1f).fillMaxWidth().rotate(180f))
                PlayerPanel(state, 1, Modifier.weight(1f).fillMaxWidth())
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.players.size) { i -> PlayerPanel(state, i, Modifier.fillMaxWidth().height(300.dp)) }
            }
        }
    }

    if (confirmNew) AlertDialog(
        onDismissRequest = { confirmNew = false },
        title = { Text("Game baru?") },
        text = { Text("Damage, level, dan counter direset. Nama dan Life awal tetap.") },
        confirmButton = { TextButton({ state.newGame(); confirmNew = false }) { Text("Reset") } },
        dismissButton = { TextButton({ confirmNew = false }) { Text("Batal") } }
    )
    if (showLog) LogDialog(state) { showLog = false }
    if (showTools) RandomDialog(state.players.map { it.name }) { showTools = false }
}

@Composable
fun PlayerPanel(state: LifeState, i: Int, modifier: Modifier) {
    val c = state.players[i]
    val accent = Color(PLAYER_COLORS[i % PLAYER_COLORS.size])
    var pending by remember { mutableIntStateOf(0) }       // floating delta bubble
    var dialog by remember { mutableStateOf<String?>(null) } // "name" | "life" | "level_up" | "level_down" | "search"
    var levelTarget by remember { mutableIntStateOf(0) }

    LaunchedEffect(pending) { if (pending != 0) { delay(1500); pending = 0 } }

    fun hit(n: Int) { // n > 0 damage, n < 0 recover
        state.update(i, if (n > 0) "${c.name}: damage $n" else "${c.name}: recover ${-n}") {
            it.copy(damage = (it.damage + n).coerceAtLeast(0))
        }
        pending += -n
    }

    Card(modifier, shape = RoundedCornerShape(20.dp),
        border = BorderStroke(if (c.dead) 3.dp else 1.5.dp, if (c.dead) MaterialTheme.colorScheme.error else accent),
        colors = CardDefaults.cardColors(containerColor = accent.copy(alpha = 0.10f))) {
        Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.name, Modifier.weight(1f).clickable { dialog = "name" }, style = MaterialTheme.typography.titleMedium, color = accent)
                TextButton({ dialog = "search" }) { Text("Cari champion") }
            }

            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (c.dead) "KALAH" else c.remaining.toString(),
                        fontSize = if (c.dead) 44.sp else 72.sp, fontWeight = FontWeight.Bold,
                        color = if (c.dead) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    Text("Damage ${c.damage} / Life ${c.life}", Modifier.clickable { dialog = "life" },
                        style = MaterialTheme.typography.bodyMedium)
                }
                if (pending != 0) Text(if (pending > 0) "+$pending" else "$pending", Modifier.align(Alignment.CenterEnd),
                    fontSize = 28.sp, color = if (pending > 0) Color(0xFF5FD1C8) else Color(0xFFFF6B8A))
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(5, 1, -1, -5).forEach { n ->
                    FilledTonalButton({ hit(n) }, Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) {
                        Text(if (n > 0) "−$n" else "+${-n}", fontSize = 20.sp)
                    }
                }
            }
            Text("− = damage counter   + = recover", Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Stepper("Lv ${c.level}",
                    onMinus = { if (c.level > 0) { levelTarget = c.level - 1; dialog = "level_down" } },
                    onPlus = { if (c.level < 3) { levelTarget = c.level + 1; dialog = "level_up" } })
                Stepper("Enlighten ${c.enlighten}",
                    onMinus = { state.update(i, "${c.name}: enlighten −1") { it.copy(enlighten = (it.enlighten - 1).coerceAtLeast(0)) } },
                    onPlus = { state.update(i, "${c.name}: enlighten +1") { it.copy(enlighten = it.enlighten + 1) } })
            }
        }
    }

    when (dialog) {
        "name" -> TextDialog("Nama pemain", c.name, false, { dialog = null }) { v -> state.update(i, "Nama → $v") { it.copy(name = v.ifBlank { it.name }) }; dialog = null }
        "life" -> TextDialog("Life stat champion (kartu teratas)", c.life.toString(), true, { dialog = null }) { v ->
            v.toIntOrNull()?.let { n -> state.update(i, "${c.name}: Life → $n") { it.copy(life = n.coerceAtLeast(1)) } }; dialog = null
        }
        "level_up", "level_down" -> TextDialog(
            (if (dialog == "level_up") "Level up ke Lv $levelTarget" else "Delevel ke Lv $levelTarget") + " — Life stat kartu champion baru",
            c.life.toString(), true, { dialog = null }
        ) { v ->
            v.toIntOrNull()?.let { n -> state.update(i, "${c.name}: Lv ${c.level} → $levelTarget (Life $n)") { it.copy(level = levelTarget, life = n.coerceAtLeast(1)) } }
            dialog = null
        }
        "search" -> ChampionSearchDialog({ dialog = null }) { name, life, lvl ->
            state.update(i, "${c.name}: $name Lv$lvl (Life $life)") { it.copy(name = if (it.name.startsWith("Player")) name else it.name, life = life, level = lvl ?: it.level) }
            dialog = null
        }
    }
}

@Composable
private fun Stepper(label: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onMinus, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(36.dp)) { Text("−") }
        Text(label, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onPlus, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(36.dp)) { Text("+") }
    }
}

@Composable
private fun TextDialog(title: String, initial: String, numeric: Boolean, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            OutlinedTextField(v, { v = it }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text))
        },
        confirmButton = { TextButton({ onOk(v.trim()) }) { Text("OK") } },
        dismissButton = { TextButton(onDismiss) { Text("Batal") } }
    )
}

@Composable
private fun ChampionSearchDialog(onDismiss: () -> Unit, onPick: (String, Int, Int?) -> Unit) {
    val scope = rememberCoroutineScope()
    var q by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var res by remember { mutableStateOf<List<Triple<String, Int, Int?>>>(emptyList()) }

    fun go() {
        if (q.isBlank()) return
        scope.launch {
            loading = true; err = null
            try {
                res = Api.cardSearch(q.trim())
                    .filter { !it.isNull("life") && it.optInt("life", 0) > 0 }
                    .map { Triple(it.optString("name"), it.optInt("life"), if (it.isNull("level")) null else it.optInt("level")) }
                    .distinct()
                if (res.isEmpty()) err = "Tidak ada champion/ally dengan Life ditemukan."
            } catch (e: Exception) { err = e.message ?: "Error" }
            loading = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Cari kartu (isi Life otomatis)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(q, { q = it }, Modifier.weight(1f), singleLine = true, label = { Text("Nama, mis. Lorraine") })
                    Button({ go() }, Modifier.align(Alignment.CenterVertically)) { Text("Cari") }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(res) { (n, life, lvl) ->
                        Text("$n${lvl?.let { " — Lv $it" } ?: ""} • Life $life",
                            Modifier.fillMaxWidth().clickable { onPick(n, life, lvl) }.padding(vertical = 8.dp))
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onDismiss) { Text("Tutup") } }
    )
}

@Composable
private fun LogDialog(state: LifeState, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Riwayat") },
        text = {
            if (state.log.isEmpty()) Text("Belum ada perubahan.")
            else LazyColumn(Modifier.heightIn(max = 360.dp)) { items(state.log.toList()) { Text("• ${it.text}", Modifier.padding(vertical = 3.dp)) } }
        },
        confirmButton = { TextButton(onDismiss) { Text("Tutup") } },
        dismissButton = { TextButton({ state.undo() }, enabled = state.log.isNotEmpty()) { Text("Undo terakhir") } }
    )
}

@Composable
private fun RandomDialog(names: List<String>, onDismiss: () -> Unit) {
    var out by remember { mutableStateOf("—") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Dadu & koin") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(out, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button({ out = "D6: ${Random.nextInt(1, 7)}" }) { Text("D6") }
                    Button({ out = if (Random.nextBoolean()) "Kepala" else "Ekor" }) { Text("Koin") }
                    Button({ out = "Giliran pertama: ${names.random()}" }) { Text("Pemain acak") }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Tutup") } }
    )
}
