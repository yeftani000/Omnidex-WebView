package com.example.omnidex

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.border
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

/**
 * Grand Archive champion tracker (damage-counter model).
 *  - damage counters start at 0 and go up; the big number is the damage on the champion
 *  - Life is the printed stat of the TOP champion card; remaining life = Life - damage
 *  - when the level changes, Life is taken from the champion's card data (api.gatcg.com)
 *  - the champion dies when damage >= Life
 */
data class Counter(val name: String, val value: Int = 0)

data class Champ(
    val name: String,
    val life: Int = 20,
    val damage: Int = 0,
    val level: Int = 0,
    val counters: List<Counter> = emptyList(),
    val lineage: String? = null,                       // champion lineage, e.g. "Lorraine"
    val levelOptions: Map<Int, List<Int>> = emptyMap(), // level -> possible Life values (from card data)
    val counterHints: List<String> = emptyList(),       // counter names found in this champion's card text
    val lifeMod: Int = 0,                               // +/- Life from effects (e.g. Exia, Jin, Dante)
    val spirit: String? = null,                         // Level 0 Spirit champion card
    val spiritLife: Int? = null,
    val spiritImage: String? = null,                    // card image URLs (for the panel background)
    val levelImages: Map<Int, String> = emptyMap()      // champion card image per level (from card data)
) {
    /** Image of the card that is "on top" now: Spirit at Lv 0, otherwise the champion card of this level. */
    val activeImage: String? get() = if (level == 0) spiritImage ?: levelImages[0] else levelImages[level] ?: spiritImage
    val maxLife get() = life + lifeMod
    val remaining get() = maxLife - damage
    val dead get() = maxLife > 0 && damage >= maxLife
    /** Possible Life values for [level]: Lv0 comes from the Spirit card, Lv1+ from the lineage card data. */
    fun optionsFor(level: Int): List<Int> =
        if (level == 0) listOfNotNull(spiritLife).ifEmpty { levelOptions[0].orEmpty() } else levelOptions[level].orEmpty()
}

data class LogEntry(val player: Int, val text: String, val before: Champ, val kind: String = "", val time: Long = 0L, val delta: Int = 0)

private val PLAYER_COLORS = listOf(0xFF6FB6FF, 0xFFE8B84A, 0xFFFF6B8A, 0xFF5FD1C8)
/** Special counters defined in the Comprehensive Rules (Game Mechanics - Counters). Damage is tracked separately. */
private val OFFICIAL_COUNTERS = listOf("Buff", "Debuff", "Bulwark", "Durability", "Enlighten", "Level", "Omen", "Static", "Wither")
private val HINT_STOPWORDS = setOf("a", "an", "the", "of", "each", "that", "those", "these", "any", "more", "no", "one", "fewer",
    "additional", "this", "its", "n", "x", "y", "damage", "such", "other", "or", "and", "up", "remaining", "as", "many", "same",
    "all", "with", "without", "your", "their", "his", "her", "it", "to", "from", "on", "if", "for", "per", "total", "extra", "new", "two", "three")

/** Finds "<word> counter(s)" in card text, e.g. "quest counter", "sheen counters". */
fun extractCounterNames(text: String): Set<String> =
    Regex("""\b([A-Za-z][A-Za-z-]{2,})\s+counters?\b""", RegexOption.IGNORE_CASE).findAll(text)
        .map { it.groupValues[1].lowercase() }.filter { it !in HINT_STOPWORDS }
        .map { it.replaceFirstChar { c -> c.uppercase() } }.toSet()

private fun Champ.toJson(): JSONObject {
    val c = JSONArray(); counters.forEach { c.put(JSONObject().put("n", it.name).put("v", it.value)) }
    val lo = JSONObject(); levelOptions.forEach { (k, v) -> lo.put(k.toString(), JSONArray(v)) }
    return JSONObject().put("name", name).put("life", life).put("damage", damage).put("level", level)
        .put("counters", c).put("lineage", lineage ?: JSONObject.NULL).put("lo", lo)
        .put("hints", JSONArray(counterHints)).put("mod", lifeMod)
        .put("spirit", spirit ?: JSONObject.NULL).put("sl", spiritLife ?: JSONObject.NULL)
        .put("si", spiritImage ?: JSONObject.NULL)
        .put("li", JSONObject().also { j -> levelImages.forEach { (k, v) -> j.put(k.toString(), v) } })
}

private fun champFromJson(o: JSONObject): Champ {
    val counters = mutableListOf<Counter>()
    o.optJSONArray("counters")?.objs()?.forEach { counters += Counter(it.optString("n"), it.optInt("v")) }
    val lo = mutableMapOf<Int, List<Int>>()
    o.optJSONObject("lo")?.let { j ->
        j.keys().forEach { k ->
            val a = j.optJSONArray(k) ?: return@forEach
            lo[k.toInt()] = (0 until a.length()).map { a.getInt(it) }
        }
    }
    return Champ(
        o.getString("name"), o.getInt("life"), o.getInt("damage"), o.getInt("level"), counters,
        if (o.isNull("lineage")) null else o.optString("lineage"), lo,
        o.optJSONArray("hints")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
        o.optInt("mod", 0),
        if (o.isNull("spirit")) null else o.optString("spirit"),
        if (o.isNull("sl")) null else o.optInt("sl"),
        if (o.isNull("si")) null else o.optString("si"),
        o.optJSONObject("li")?.let { j -> j.keys().asSequence().associate { k -> k.toInt() to j.getString(k) } } ?: emptyMap()
    )
}

class LifeState(ctx: android.content.Context) {
    private val prefs = ctx.getSharedPreferences("omnidex", 0)
    val players = mutableStateListOf<Champ>()
    val log = mutableStateListOf<LogEntry>()

    init {
        prefs.getString("life_state_v2", null)?.let { raw ->
            runCatching { JSONArray(raw).objs().forEach { players += champFromJson(it) } }
        }
        if (players.isEmpty()) resetPlayers(2)
    }

    private fun save() {
        val a = JSONArray(); players.forEach { a.put(it.toJson()) }
        prefs.edit().putString("life_state_v2", a.toString()).apply()
    }

    fun resetPlayers(n: Int) {
        val old = players.toList()
        players.clear(); log.clear()
        repeat(n) { i -> players += old.getOrNull(i)?.copy(damage = 0, counters = emptyList()) ?: Champ("Player ${i + 1}") }
        save()
    }

    /** New game: damage and counters back to 0. Names, champion and level data stay. */
    fun newGame() {
        val old = players.toList()
        players.clear(); log.clear()
        old.forEach { players += it.copy(damage = 0, counters = emptyList()) }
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

    /** One damage step (+1 / -1). Steps within 1.5 s on the same player merge into a single history entry, so a long press is one undo. */
    fun bumpDamage(i: Int, n: Int): Boolean {
        val before = players[i]
        val after = before.copy(damage = (before.damage + n).coerceAtLeast(0))
        if (after == before) return false
        val now = System.currentTimeMillis()
        val top = log.firstOrNull()
        if (top != null && top.player == i && top.kind == "dmg" && now - top.time < 1500) {
            val total = top.delta + n
            log[0] = top.copy(text = "${before.name}: ${if (total > 0) "+" else "−"}${kotlin.math.abs(total)} damage", time = now, delta = total)
        } else {
            log.add(0, LogEntry(i, "${before.name}: ${if (n > 0) "+" else "−"}${kotlin.math.abs(n)} damage", before, "dmg", now, n))
            if (log.size > 200) log.removeAt(log.size - 1)
        }
        players[i] = after
        save()
        return true
    }

    fun undo() {
        val e = log.firstOrNull() ?: return
        players[e.player] = e.before
        log.removeAt(0)
        save()
    }
}

/** One button on the radial wheel around the centre orb. */
class OrbAction(
    val icon: ImageVector? = null, val text: String? = null,
    val enabled: Boolean = true, val active: Boolean = false, val keepOpen: Boolean = false,
    val onClick: () -> Unit
)

@Composable
fun LifeScreen(onExit: () -> Unit, locked: Boolean = true, onToggleLock: () -> Unit = {}) {
    val tablet = isTablet()
    val ctx = LocalContext.current
    val state = remember { LifeState(ctx) }
    var showTools by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var confirmNew by remember { mutableStateOf(false) }
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    val landscape = cfg.screenWidthDp > cfg.screenHeightDp
    val prefs = ctx.getSharedPreferences("omnidex", 0)
    // tablet landscape, 2 players: 0 = side by side, 1 = side by side facing each player, 2 = stacked (opponent upside down)
    var layoutMode by remember { mutableIntStateOf(prefs.getInt("life_layout", 0)) }
    val n = state.players.size
    val sideBySide = tablet && landscape && layoutMode != 2

    androidx.activity.compose.BackHandler { onExit() }

    Box(Modifier.fillMaxSize().displayCutoutPadding()) {
        when {
            n == 2 && sideBySide -> Row(Modifier.fillMaxSize().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PlayerPanel(state, 0, Modifier.weight(1f).fillMaxHeight().let { if (layoutMode == 1) it.rotateQuarter(true) else it })
                PlayerPanel(state, 1, Modifier.weight(1f).fillMaxHeight().let { if (layoutMode == 1) it.rotateQuarter(false) else it })
            }
            n == 2 -> Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Player 1 at the bottom (facing you), Player 2 at the top (rotated for the opponent)
                PlayerPanel(state, 1, Modifier.weight(1f).fillMaxWidth().rotate(180f), turn = 180f)
                PlayerPanel(state, 0, Modifier.weight(1f).fillMaxWidth())
            }
            else -> {
                // 3-4 players: grid, the top row is turned toward the players on the far side
                val top = if (n == 3) listOf(2, 1) else listOf(3, 1)
                val bottom = if (n == 3) listOf(0) else listOf(0, 2)
                Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        top.forEach { PlayerPanel(state, it, Modifier.weight(1f).fillMaxHeight().rotate(180f), turn = 180f) }
                    }
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        bottom.forEach { PlayerPanel(state, it, Modifier.weight(1f).fillMaxHeight()) }
                    }
                }
            }
        }

        // every global control lives in the wheel around the centre orb: tap = open/close, hold = new game
        val actions = buildList {
            add(OrbAction(Icons.Filled.Close) { onExit() })
            add(OrbAction(text = "$n P") { state.resetPlayers(if (n >= 4) 2 else n + 1) })
            add(OrbAction(Icons.Filled.Star) { showTools = true })
            add(OrbAction(Icons.Filled.List) { showLog = true })
            add(OrbAction(UndoIcon, enabled = state.log.isNotEmpty()) { state.undo() })
            add(OrbAction(Icons.Filled.Lock, active = locked, keepOpen = true) { onToggleLock() })
            if (tablet && landscape && n == 2) add(OrbAction(Icons.Filled.Refresh) {
                layoutMode = (layoutMode + 1) % 3
                prefs.edit().putInt("life_layout", layoutMode).apply()
            })
        }
        CenterOrb(Modifier.align(Alignment.Center), actions) { confirmNew = true }
    }

    if (confirmNew) AlertDialog(
        onDismissRequest = { confirmNew = false },
        title = { Text("New game?") },
        text = { Text("Damage and all counters reset to 0. Names, champions and levels are kept.") },
        confirmButton = { TextButton({ state.newGame(); confirmNew = false }) { Text("Reset") } },
        dismissButton = { TextButton({ confirmNew = false }) { Text("Cancel") } }
    )
    if (showLog) LogDialog(state) { showLog = false }
    if (showTools) RandomDialog(state.players.map { it.name }) { showTools = false }
}

/** Round button at the seam between the players. Tap: wheel of controls expands. Hold: new game. */
@Composable
private fun CenterOrb(modifier: Modifier, actions: List<OrbAction>, onHold: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val p by animateFloatAsState(if (open) 1f else 0f, spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMedium), label = "orb")
    val radius = with(androidx.compose.ui.platform.LocalDensity.current) { 104.dp.toPx() }
    // the container is big enough to contain the whole wheel (children outside a parent's bounds would not receive touches)
    Box(modifier.size(280.dp), contentAlignment = Alignment.Center) {
        if (p > 0.01f) actions.forEachIndexed { idx, a ->
            val ang = Math.toRadians(-90.0 + idx * 360.0 / actions.size)
            Box(
                Modifier.offset { androidx.compose.ui.unit.IntOffset((kotlin.math.cos(ang) * radius * p).toInt(), (kotlin.math.sin(ang) * radius * p).toInt()) }
                    .size(50.dp).graphicsLayer { alpha = p.coerceIn(0f, 1f); scaleX = 0.4f + 0.6f * p; scaleY = 0.4f + 0.6f * p }
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(if (a.active) Color(0xF02A5CA8) else Color(0xE6182038))
                    .border(1.dp, Color.White.copy(alpha = 0.35f), androidx.compose.foundation.shape.CircleShape)
                    .clickable(enabled = a.enabled) { a.onClick(); if (!a.keepOpen) open = false },
                contentAlignment = Alignment.Center
            ) {
                val tint = Color.White.copy(alpha = if (a.enabled) 1f else 0.35f)
                if (a.icon != null) Icon(a.icon, null, tint = tint) else Text(a.text.orEmpty(), color = tint, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
        Box(
            Modifier.size(60.dp).clip(androidx.compose.foundation.shape.CircleShape)
                .background(Brush.radialGradient(listOf(Color(0xFF5BB5FF), Color(0xFF1B3A8A))))
                .border(2.dp, Color.White.copy(alpha = 0.75f), androidx.compose.foundation.shape.CircleShape)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { open = !open },
                        onLongPress = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); open = false; onHold() }
                    )
                },
            contentAlignment = Alignment.Center
        ) { Icon(if (open) Icons.Filled.Close else Icons.Filled.Menu, null, tint = Color.White) }
    }
}

@Composable
fun PlayerPanel(state: LifeState, i: Int, modifier: Modifier, turn: Float = 0f) {
    val c = state.players[i]
    val big = isTablet()
    val accent = Color(PLAYER_COLORS[i % PLAYER_COLORS.size])
    var pending by remember { mutableIntStateOf(0) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var showDetails by remember { mutableStateOf(false) }
    var levelTarget by remember { mutableIntStateOf(0) }
    var counterIdx by remember { mutableIntStateOf(0) }
    val maxLevel = maxOf(3, c.levelOptions.keys.maxOrNull() ?: 0)

    LaunchedEffect(pending) { if (pending != 0) { delay(1500); pending = 0 } }

    fun setLevel(target: Int, life: Int) {
        state.update(i, "${c.name}: Lv ${c.level} → $target (Life $life)") { it.copy(level = target, life = life.coerceAtLeast(1)) }
    }
    fun changeLevel(target: Int) { levelTarget = target; dialog = "level_choose" }

    Card(modifier, shape = RoundedCornerShape(20.dp),
        border = BorderStroke(if (c.dead) 3.dp else 1.5.dp, if (c.dead) MaterialTheme.colorScheme.error else accent),
        colors = CardDefaults.cardColors(containerColor = accent.copy(alpha = 0.10f))) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val narrow = maxWidth < 260.dp
            // background = art of the selected card, cached locally as WebP
            CachedBackdrop(c.activeImage, Modifier.matchParentSize())
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color(0x590B1220), Color(0x330B1220), Color(0x8C0B1220)))))

            // whole left / right strips are the - / + buttons (hold to repeat)
            Row(Modifier.fillMaxSize()) {
                RepeatButton("−", Modifier.weight(0.34f).fillMaxHeight(), leftSide = true, dim = c.damage == 0) { if (state.bumpDamage(i, -1)) pending -= 1 }
                Spacer(Modifier.weight(0.32f))
                RepeatButton("+", Modifier.weight(0.34f).fillMaxHeight(), leftSide = false) { state.bumpDamage(i, 1); pending += 1 }
            }

            // centre: damage + life left
            Box(Modifier.align(Alignment.Center)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clip(RoundedCornerShape(22.dp)).background(Color(0x73101830))
                        .clickable { dialog = "damage" }.padding(horizontal = if (narrow) 10.dp else 18.dp, vertical = 8.dp)) {
                    AnimatedContent(
                        targetState = c.damage,
                        transitionSpec = {
                            if (targetState > initialState) (slideInVertically { -it / 2 } + fadeIn() + scaleIn(initialScale = 0.8f)) togetherWith (slideOutVertically { it / 2 } + fadeOut())
                            else (slideInVertically { it / 2 } + fadeIn() + scaleIn(initialScale = 0.8f)) togetherWith (slideOutVertically { -it / 2 } + fadeOut())
                        }, label = "damage"
                    ) { d -> Text(d.toString(), fontSize = if (big) 110.sp else if (narrow) 52.sp else 76.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center) }
                    Text(
                        if (c.dead) "DEFEATED • damage ≥ Life ${c.maxLife}"
                        else "Life left ${c.remaining} / ${c.maxLife}" + if (c.lifeMod != 0) "  (${c.life}${if (c.lifeMod > 0) "+" else ""}${c.lifeMod})" else "",
                        Modifier.clickable { dialog = "life" },
                        style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, maxLines = 2,
                        color = if (c.dead) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                }
                if (pending != 0) Text(if (pending > 0) "+$pending" else "$pending", Modifier.align(Alignment.TopEnd).offset(y = (-26).dp),
                    fontSize = 26.sp, color = if (pending > 0) Color(0xFFFF6B8A) else Color(0xFF5FD1C8))
            }

            // top-left: who + level; tap for everything else (Spirit, Champion, Lv, Life mod, counters)
            Column(
                Modifier.align(Alignment.TopStart).padding(10.dp).widthIn(max = maxWidth - 20.dp).clip(RoundedCornerShape(14.dp))
                    .background(Color(0x80101830)).clickable { showDetails = true }.padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(c.name, color = accent, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(8.dp))
                    Text("Lv ${c.level}", fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Filled.Edit, null, Modifier.size(14.dp))
                }
                val sub = listOfNotNull(c.spirit, c.lineage).joinToString(" • ")
                Text(if (sub.isEmpty()) "+ Choose Spirit & Champion" else sub, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                    color = if (sub.isEmpty()) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.85f))
            }

            // bottom: counters only when there are some
            if (c.counters.isNotEmpty()) Row(
                Modifier.align(Alignment.BottomCenter).padding(10.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                c.counters.forEachIndexed { idx, ct ->
                    CounterChip(ct,
                        onMinus = { state.update(i, "${c.name}: ${ct.name} −1") { p -> p.withCounter(idx) { it.copy(value = (it.value - 1).coerceAtLeast(0)) } } },
                        onPlus = { state.update(i, "${c.name}: ${ct.name} +1") { p -> p.withCounter(idx) { it.copy(value = it.value + 1) } } },
                        onEdit = { counterIdx = idx; dialog = "counter_edit" })
                }
            }
        }
    }

    if (showDetails) androidx.compose.ui.window.Dialog(onDismissRequest = { showDetails = false }) {
        Surface(Modifier.graphicsLayer { rotationZ = turn }, shape = RoundedCornerShape(24.dp), color = Color(0xF21A2140), contentColor = Color.White) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(c.name, Modifier.weight(1f).clickable { dialog = "name" }, style = MaterialTheme.typography.titleLarge, color = accent)
                    IconButton({ showDetails = false }) { Icon(Icons.Filled.Close, "Close") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PickerButton("Spirit", c.spirit, Modifier.weight(1f)) { dialog = "spirit" }
                    PickerButton("Champion", c.lineage, Modifier.weight(1f)) { dialog = "champion" }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Stepper("Lv ${c.level}",
                        onMinus = { if (c.level > 0) changeLevel(c.level - 1) },
                        onPlus = { if (c.level < maxLevel) changeLevel(c.level + 1) })
                    ModChip(c.lifeMod,
                        onMinus = { state.update(i, "${c.name}: Life mod ${c.lifeMod - 1}") { it.copy(lifeMod = it.lifeMod - 1) } },
                        onPlus = { state.update(i, "${c.name}: Life mod ${c.lifeMod + 1}") { it.copy(lifeMod = it.lifeMod + 1) } })
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    c.counters.forEachIndexed { idx, ct ->
                        CounterChip(ct,
                            onMinus = { state.update(i, "${c.name}: ${ct.name} −1") { p -> p.withCounter(idx) { it.copy(value = (it.value - 1).coerceAtLeast(0)) } } },
                            onPlus = { state.update(i, "${c.name}: ${ct.name} +1") { p -> p.withCounter(idx) { it.copy(value = it.value + 1) } } },
                            onEdit = { counterIdx = idx; dialog = "counter_edit" })
                    }
                    AssistChip({ dialog = "counter_add" }, { Text("+ Counter") },
                        colors = AssistChipDefaults.assistChipColors(containerColor = Color(0x8C101830), labelColor = Color.White))
                }
            }
        }
    }

    when (dialog) {
        "name" -> TextDialog("Player name", c.name, false, { dialog = null }) { v ->
            state.update(i, "Name → $v") { it.copy(name = v.ifBlank { it.name }) }; dialog = null
        }
        "damage" -> TextDialog("Set damage", c.damage.toString(), true, { dialog = null }) { v ->
            v.toIntOrNull()?.let { n -> state.update(i, "${c.name}: damage → $n") { it.copy(damage = n.coerceAtLeast(0)) } }; dialog = null
        }
        "life" -> TextDialog("Life (top champion card)", c.life.toString(), true, { dialog = null }) { v ->
            v.toIntOrNull()?.let { n -> state.update(i, "${c.name}: Life → $n") { it.copy(life = n.coerceAtLeast(1)) } }; dialog = null
        }
        "level_manual" -> TextDialog("Lv $levelTarget — enter the champion's Life (no card data)", c.life.toString(), true, { dialog = null }) { v ->
            v.toIntOrNull()?.let { setLevel(levelTarget, it) }; dialog = null
        }
        "level_choose" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Level ${c.level} → $levelTarget") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val opts = c.optionsFor(levelTarget)
                    val src = if (levelTarget == 0) "Spirit ${c.spirit ?: ""}" else "Lineage ${c.lineage ?: ""}"
                    if (opts.isNotEmpty()) {
                        Text("$src (card data):", style = MaterialTheme.typography.labelMedium)
                        opts.forEach { l ->
                            Button({ setLevel(levelTarget, l); dialog = null }, Modifier.fillMaxWidth()) { Text("Lv $levelTarget • Life $l") }
                        }
                    } else if (c.lineage != null || c.spirit != null) {
                        Text("No data for Lv $levelTarget in $src.", style = MaterialTheme.typography.bodySmall)
                    }
                    if (levelTarget == 0) OutlinedButton({ dialog = "spirit" }, Modifier.fillMaxWidth()) { Text("Change Spirit…") }
                    else OutlinedButton({ dialog = "champion_level" }, Modifier.fillMaxWidth()) { Text("Change champion (other lineage)…") }
                    TextButton({ dialog = "level_manual" }, Modifier.fillMaxWidth()) { Text("Enter Life manually") }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton({ dialog = null }) { Text("Cancel") } }
        )
        "champion_level" -> ChampionPickDialog({ dialog = null }) { lineage, options, hints, images ->
            val life = options[levelTarget]?.firstOrNull()
            if (life != null) {
                state.update(i, "${c.name}: changed champion → $lineage Lv $levelTarget (Life $life)") { p ->
                    p.copy(lineage = lineage, levelOptions = options, counterHints = hints, levelImages = images, level = levelTarget, life = life)
                }
                dialog = null
            } else {
                // new lineage has no data for that level -> store lineage, ask Life manually
                state.update(i, "${c.name}: changed champion → $lineage") { p -> p.copy(lineage = lineage, levelOptions = options, counterHints = hints, levelImages = images) }
                dialog = "level_manual"
            }
        }
        "champion" -> ChampionPickDialog({ dialog = null }) { lineage, options, hints, images ->
            state.update(i, "${c.name}: champion $lineage") { p ->
                // keep the current level; take Life for it from the card data when available
                val life = (if (p.level == 0) p.spiritLife else options[p.level]?.firstOrNull()) ?: p.life
                p.copy(lineage = lineage, levelOptions = options, counterHints = hints, levelImages = images, life = life)
            }
            dialog = null
        }
        "spirit" -> SpiritPickDialog({ dialog = null }) { name, life, image ->
            state.update(i, "${c.name}: Spirit $name (Life $life)") { p ->
                p.copy(spirit = name, spiritLife = life, spiritImage = image, life = if (p.level == 0) life else p.life)
            }
            dialog = null
        }
        "counter_add" -> CounterAddDialog(c.counterHints, state.players.flatMap { p -> p.counters.map { it.name } }, c.counters.map { it.name }, { dialog = null }) { n ->
            state.update(i, "${c.name}: counter $n") { it.copy(counters = it.counters + Counter(n)) }; dialog = null
        }
        "counter_edit" -> {
            val ct = c.counters.getOrNull(counterIdx)
            if (ct == null) dialog = null
            else CounterEditDialog(ct, { dialog = null },
                onRename = { n -> state.update(i, "${c.name}: ${ct.name} → $n") { p -> p.withCounter(counterIdx) { it.copy(name = n) } }; dialog = null },
                onDelete = { state.update(i, "${c.name}: removed counter ${ct.name}") { p -> p.copy(counters = p.counters.filterIndexed { x, _ -> x != counterIdx }) }; dialog = null })
        }
    }
}

private fun Champ.withCounter(idx: Int, f: (Counter) -> Counter) =
    copy(counters = counters.mapIndexed { x, c -> if (x == idx) f(c) else c })

@Composable
private fun CounterChip(ct: Counter, onMinus: () -> Unit, onPlus: () -> Unit, onEdit: () -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = Color(0x8C101830), contentColor = Color.White) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onMinus, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.defaultMinSize(minWidth = 1.dp)) { Text("−") }
            Text("${ct.name} ${ct.value}", Modifier.clickable(onClick = onEdit), style = MaterialTheme.typography.labelLarge)
            TextButton(onPlus, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.defaultMinSize(minWidth = 1.dp)) { Text("+") }
        }
    }
}

/** Big press-and-hold button: one step immediately, then repeats (and speeds up) while held. */
@Composable
private fun RepeatButton(label: String, modifier: Modifier, leftSide: Boolean, dim: Boolean = false, onStep: () -> Unit) {
    val scope = rememberCoroutineScope()
    val step by rememberUpdatedState(onStep)
    var pressed by remember { mutableStateOf(false) }
    val sc by animateFloatAsState(if (pressed) 0.94f else 1f, spring(dampingRatio = 0.55f), label = "repeatPress")
    Box(
        modifier.graphicsLayer { scaleX = sc; scaleY = sc }.clip(RoundedCornerShape(24.dp))
            // soft left-to-right fade instead of a solid box: strongest at the outer edge, transparent toward the counter
            .background(Brush.horizontalGradient(
                (if (pressed) Color(0xCC2A4080) else Color(0x99101830)).let { c -> if (leftSide) listOf(c, Color.Transparent) else listOf(Color.Transparent, c) }
            ))
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    pressed = true
                    val job = scope.launch {
                        step()
                        delay(380)
                        var d = 170L
                        while (true) { step(); delay(d); d = (d * 0.88).toLong().coerceAtLeast(50L) }
                    }
                    try { tryAwaitRelease() } finally { job.cancel(); pressed = false }
                })
            },
        contentAlignment = Alignment.Center
    ) { Text(label, fontSize = 48.sp, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = if (dim) 0.35f else 1f)) }
}

@Composable
private fun PickerButton(label: String, value: String?, modifier: Modifier, onClick: () -> Unit) {
    if (value == null) {
        Button(onClick, modifier.height(40.dp), contentPadding = PaddingValues(horizontal = 8.dp)) {
            Text("+ Choose $label", maxLines = 1, fontWeight = FontWeight.Bold)
        }
    } else {
        FilledTonalButton(onClick, modifier.height(40.dp), contentPadding = PaddingValues(horizontal = 8.dp),
            colors = ButtonDefaults.filledTonalButtonColors(containerColor = Color(0x8C101830), contentColor = Color.White)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                Text(value, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ModChip(mod: Int, onMinus: () -> Unit, onPlus: () -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = Color(0x8C101830), contentColor = Color.White) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onMinus, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.defaultMinSize(minWidth = 1.dp)) { Text("−") }
            Text("Life ${if (mod > 0) "+" else ""}$mod", style = MaterialTheme.typography.labelLarge,
                color = if (mod != 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            TextButton(onPlus, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.defaultMinSize(minWidth = 1.dp)) { Text("+") }
        }
    }
}

@Composable
private fun Stepper(label: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(Color(0x66101830))) {
        OutlinedButton(onMinus, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(34.dp),
            colors = ButtonDefaults.outlinedButtonColors(containerColor = Color(0x8C101830), contentColor = Color.White)) { Text("−") }
        Text(label, Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onPlus, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(34.dp),
            colors = ButtonDefaults.outlinedButtonColors(containerColor = Color(0x8C101830), contentColor = Color.White)) { Text("+") }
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
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun CounterAddDialog(hints: List<String>, used: List<String>, existing: List<String>, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf("") }
    val fromChampion = hints.distinct()
    val official = OFFICIAL_COUNTERS.filter { it !in fromChampion }
    val others = used.distinct().filter { u -> u !in fromChampion && official.none { it.equals(u, true) } }
    @Composable
    fun group(title: String, items: List<String>) {
        if (items.isEmpty()) return
        Text(title, style = MaterialTheme.typography.labelMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items.forEach { s -> AssistChip({ onOk(s) }, { Text(s) }) }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Add counter") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                group("From the champion's cards (tap to add)", fromChampion)
                group("Official counters (Comprehensive Rules)", official)
                group("Already used in this game", others)
                OutlinedTextField(v, { v = it }, singleLine = true, label = { Text("Counter name (empty = generic Counter)") })
            }
        },
        // blank name -> generic "Counter" (numbered when one already exists)
        confirmButton = { TextButton({ onOk(v.trim().ifBlank { genericName(existing) }) }) { Text(if (v.isBlank()) "Add (generic)" else "Add") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } }
    )
}

private fun genericName(existing: List<String>): String {
    if (existing.none { it.equals("Counter", true) }) return "Counter"
    var n = 2
    while (existing.any { it.equals("Counter $n", true) }) n++
    return "Counter $n"
}

@Composable
private fun CounterEditDialog(ct: Counter, onDismiss: () -> Unit, onRename: (String) -> Unit, onDelete: () -> Unit) {
    var v by remember { mutableStateOf(ct.name) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Counter: ${ct.name}") },
        text = { OutlinedTextField(v, { v = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton({ if (v.isNotBlank()) onRename(v.trim()) }) { Text("Save") } },
        dismissButton = { TextButton(onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) } }
    )
}

private var lineageCache: List<JSONObject>? = null

private fun JSONObject.intStat(key: String): Int? = when (val v = opt(key)) {
    is Number -> v.toInt()
    is String -> v.toIntOrNull()
    is JSONObject -> (v.opt("value") as? Number)?.toInt() ?: v.optString("value").toIntOrNull()
    else -> null
}

/** Pick a champion lineage; fetches each card to build level -> Life from the real card data. */
@Composable
private fun ChampionPickDialog(onDismiss: () -> Unit, onPicked: (String, Map<Int, List<Int>>, List<String>, Map<Int, String>) -> Unit) {
    val scope = rememberCoroutineScope()
    var q by remember { mutableStateOf("") }
    var all by remember { mutableStateOf(lineageCache ?: emptyList()) }
    var loading by remember { mutableStateOf(lineageCache == null) }
    var err by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        if (lineageCache == null) {
            try { lineageCache = Api.championLineages().sortedBy { it.optString("name") }; all = lineageCache!! }
            catch (e: Exception) { err = "Failed to load champion list: ${e.message}" }
            loading = false
        }
    }

    fun pick(lin: JSONObject) {
        scope.launch {
            loading = true; err = null
            try {
                val cards = lin.optJSONArray("cards")?.objs().orEmpty()
                val details = coroutineScope {
                    cards.map { c -> async { runCatching { Api.cardBySlug(c.getString("slug")) }.getOrNull() } }.awaitAll()
                }.filterNotNull()
                val opts = mutableMapOf<Int, MutableList<Int>>()
                val hints = sortedSetOf<String>()
                val images = mutableMapOf<Int, String>()
                for (d in details) {
                    hints += extractCounterNames(d.optString("effect_raw") + " " + d.optString("effect"))
                    val t = d.optJSONArray("types")
                    val isChamp = t == null || t.length() == 0 || (0 until t.length()).any { t.optString(it).equals("CHAMPION", true) }
                    val lvl = d.intStat("level"); val life = d.intStat("life")
                    if (isChamp && lvl != null && life != null && life > 0) {
                        val l = opts.getOrPut(lvl) { mutableListOf() }
                        if (life !in l) l += life
                        if (lvl !in images) cardImageUrl(d)?.let { images[lvl] = it }
                    }
                }
                if (opts.isEmpty()) err = "Life data not found for ${lin.optString("name")}."
                else onPicked(lin.optString("name"), opts.mapValues { it.value.sorted() }, hints.toList(), images)
            } catch (e: Exception) { err = e.message ?: "Error" }
            loading = false
        }
    }

    val shown = remember(q, all) { all.filter { q.isBlank() || it.optString("name").contains(q, true) } }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Choose champion") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search, e.g. Lorraine / Merlin") })
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    items(shown) { lin ->
                        Text(lin.optString("name"), Modifier.fillMaxWidth().clickable(enabled = !loading) { pick(lin) }.padding(vertical = 10.dp))
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onDismiss) { Text("Close") } }
    )
}

/** Level 0 champions ("Spirit") — Life comes from the Spirit card. */
@Composable
private fun SpiritPickDialog(onDismiss: () -> Unit, onPicked: (String, Int, String?) -> Unit) {
    var list by remember { mutableStateOf(spiritCache ?: emptyList()) }
    var loading by remember { mutableStateOf(spiritCache == null) }
    var err by remember { mutableStateOf<String?>(null) }
    var q by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        if (spiritCache == null) {
            try {
                var cards = Api.cardsSearch("type=CHAMPION&sort=level&page_size=50")
                var lv0 = cards.filter { it.intStat("level") == 0 && (it.intStat("life") ?: 0) > 0 }
                if (lv0.isEmpty()) {
                    cards = Api.cardsSearch("name=Spirit&page_size=50")
                    lv0 = cards.filter { it.intStat("level") == 0 && (it.intStat("life") ?: 0) > 0 }
                }
                val res = lv0.map { Triple(it.optString("name"), it.intStat("life") ?: 0, cardImageUrl(it)) }.distinctBy { it.first to it.second }.sortedBy { it.first }
                if (res.isEmpty()) err = "Spirit data not found. Enter Life manually (tap the Life left text)."
                else { spiritCache = res; list = res }
            } catch (e: Exception) { err = "Failed to load Spirits: ${e.message}" }
            loading = false
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Choose Spirit (Lv 0)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Search Spirit") }, leadingIcon = { Icon(Icons.Filled.Search, null) })
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(list.filter { q.isBlank() || it.first.contains(q.trim(), true) }) { (n, life, img) ->
                        Row(Modifier.fillMaxWidth().clickable { onPicked(n, life, img) }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CachedThumb(img, Modifier.width(40.dp).height(56.dp))
                            Text("$n • Life $life")
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onDismiss) { Text("Close") } }
    )
}

private var spiritCache: List<Triple<String, Int, String?>>? = null

/** Image URL of a card JSON (default edition when present, otherwise the first edition). */
private fun cardImageUrl(c: JSONObject): String? {
    val eds = (c.optJSONArray("editions") ?: c.optJSONArray("result_editions"))?.objs().orEmpty()
    val e = eds.firstOrNull { it.optBoolean("is_default") } ?: eds.firstOrNull() ?: return null
    if (e.isNull("image")) return null
    val p = e.optString("image")
    return if (p.isBlank()) null else if (p.startsWith("http")) p else "https://api.gatcg.com$p"
}

@Composable
private fun LogDialog(state: LifeState, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("History") },
        text = {
            if (state.log.isEmpty()) Text("No changes yet.")
            else LazyColumn(Modifier.heightIn(max = 360.dp)) { items(state.log.toList()) { Text("• ${it.text}", Modifier.padding(vertical = 3.dp)) } }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } },
        dismissButton = { TextButton({ state.undo() }, enabled = state.log.isNotEmpty()) { Text("Undo last") } }
    )
}

@Composable
private fun RandomDialog(names: List<String>, onDismiss: () -> Unit) {
    var out by remember { mutableStateOf("—") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Dice & coin") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(out, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button({ out = "D6: ${Random.nextInt(1, 7)}" }) { Text("D6") }
                    Button({ out = if (Random.nextBoolean()) "Heads" else "Tails" }) { Text("Coin") }
                    Button({ out = "First turn: ${names.random()}" }) { Text("Random player") }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } }
    )
}
