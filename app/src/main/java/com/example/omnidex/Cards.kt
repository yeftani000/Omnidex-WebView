package com.example.omnidex

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private const val API_BASE = "https://api.gatcg.com"

// ---- session caches
private var setsCache: List<JSONObject>? = null
private var optionsCache: JSONObject? = null

/** Card option lists (types, rarities...) shared with the deck builder. */
suspend fun cardOptionsCached(): JSONObject? = optionsCache ?: runCatching { Api.cardOptions() }.getOrNull()?.also { optionsCache = it }

// ---- helpers over the card JSON
private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }
private fun JSONObject.num(key: String): Int? = when (val v = opt(key)) {
    is Number -> v.toInt()
    is String -> v.toIntOrNull()
    else -> null
}
private fun JSONObject.str(k: String): String = if (isNull(k)) "" else optString(k)
private fun String.pretty() = lowercase().replaceFirstChar { it.uppercase() }
private fun imgUrl(path: String?): String? = path?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("http")) it else API_BASE + it }

private fun JSONObject.thumb(): String? =
    imgUrl(optJSONArray("result_editions")?.optJSONObject(0)?.str("image")
        ?: optJSONArray("editions")?.optJSONObject(0)?.str("image"))

private fun JSONObject.typeLine(): String =
    (optJSONArray("types").strings() + optJSONArray("subtypes").strings() + optJSONArray("classes").strings())
        .joinToString(" • ") { it.pretty() }

private fun JSONObject.elementsLine(): String = optJSONArray("elements").strings().joinToString("/") { it.pretty() }

private fun JSONObject.statLine(): String {
    val parts = mutableListOf<String>()
    optJSONObject("cost")?.let { c ->
        val t = c.optString("type")
        if (t.isNotBlank() && t != "none") parts += "${t.pretty()} ${c.str("value").ifBlank { "?" }}"
    }
    num("level")?.let { parts += "Lv $it" }
    num("life")?.let { parts += "Life $it" }
    num("power")?.let { parts += "Power $it" }
    num("durability")?.let { parts += "Dur $it" }
    if (!isNull("speed") && has("speed")) (opt("speed") as? Boolean)?.let { parts += if (it) "Fast" else "Slow" }
    return parts.joinToString(" • ")
}

/** Effect text trimmed around the first match, with the match highlighted. */
private fun effectSnippet(effect: String, q: String?): androidx.compose.ui.text.AnnotatedString {
    val flat = effect.replace("\n", " ")
    val needle = q?.trim().orEmpty()
    val i = if (needle.isEmpty()) -1 else flat.indexOf(needle, ignoreCase = true)
    if (i < 0) return androidx.compose.ui.text.AnnotatedString(flat)
    val start = (i - 40).coerceAtLeast(0)
    val end = (i + needle.length + 90).coerceAtMost(flat.length)
    return androidx.compose.ui.text.buildAnnotatedString {
        if (start > 0) append("…")
        append(flat.substring(start, i))
        pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold, color = Color(0xFFFFD27A)))
        append(flat.substring(i, i + needle.length))
        pop()
        append(flat.substring(i + needle.length, end))
        if (end < flat.length) append("…")
    }
}

/** Card search powered by api.gatcg.com (/cards/search, /featured-sets, /option/search). */
@Composable
fun CardsScreen() {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var setSel by remember { mutableStateOf<String?>(null) }     // featured set uuid
    var typeSel by remember { mutableStateOf<String?>(null) }
    var elementSel by remember { mutableStateOf<String?>(null) }
    var classSel by remember { mutableStateOf<String?>(null) }

    var sets by remember { mutableStateOf(setsCache ?: emptyList()) }
    var options by remember { mutableStateOf(optionsCache) }

    val results = remember { mutableStateListOf<JSONObject>() }
    var page by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var total by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var detail by remember { mutableStateOf<JSONObject?>(null) }
    var searchMode by remember { mutableIntStateOf(0) }          // 0 = card name, 1 = effect text
    var lastQuery by remember { mutableStateOf("") }
    var gen by remember { mutableIntStateOf(0) }          // invalidates in-flight requests when filters change
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) {
        if (setsCache == null) runCatching { Api.featuredSets() }.onSuccess { setsCache = it; sets = it }
        if (optionsCache == null) runCatching { Api.cardOptions() }.onSuccess { optionsCache = it; options = it }
    }

    suspend fun fetch(p: Int) {
        val myGen = gen
        loading = true; error = null
        try {
            val params = mutableListOf("page" to p.toString(), "page_size" to "30", "sort" to "name")
            if (query.isNotBlank()) params += (if (searchMode == 1) "effect" else "name") to query.trim()
            setSel?.let { id ->
                sets.firstOrNull { it.optString("uuid") == id }?.optJSONArray("sets")?.objs()
                    ?.forEach { s -> params += "prefix" to s.optString("prefix") }
            }
            typeSel?.let { params += "type" to it }
            elementSel?.let { params += "element" to it }
            classSel?.let { params += "class" to it }
            val root = Api.cardsPage(params)
            if (myGen != gen) return
            if (p == 1) results.clear()
            results.addAll(root.optJSONArray("data")?.objs().orEmpty())
            page = p
            hasMore = root.optBoolean("has_more", false)
            // warm the cache with the next page so endless scroll feels instant
            if (hasMore) scope.launch { runCatching { Api.cardsPage(params.map { if (it.first == "page") "page" to (p + 1).toString() else it }) } }
            total = root.optInt("total_cards", results.size)
        } catch (e: Exception) {
            if (myGen == gen) error = "Failed to load cards: ${e.message}"
        }
        if (myGen == gen) loading = false
    }

    // debounce: re-search whenever the query or a filter changes
    LaunchedEffect(query, searchMode, setSel, typeSel, elementSel, classSel) {
        val typing = query != lastQuery            // only wait while the text is changing; filters apply at once
        lastQuery = query
        gen++
        results.clear(); hasMore = false; total = 0; error = null; loading = true   // skeletons show immediately
        if (typing) delay(250)
        fetch(1)
    }

    // endless scroll: when the last visible item is within 6 of the end, load the next page
    LaunchedEffect(listState, hasMore, loading, gen) {
        snapshotFlow { (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) to listState.layoutInfo.totalItemsCount }
            .collect { (last, count) ->
                if (hasMore && !loading && error == null && results.isNotEmpty() && last >= count - 6) fetch(page + 1)
            }
    }

    fun opts(key: String): List<Pair<String, String>> =
        options?.optJSONArray(key)?.objs().orEmpty().map { it.optString("text", it.optString("value")) to it.opt("value").toString() }

    val wide = isWide()
    Row(Modifier.fillMaxSize()) {
    Column(Modifier.weight(if (wide) 0.42f else 1f).fillMaxHeight().statusBarsPadding().padding(horizontal = 12.dp)) {
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true,
            label = { Text(if (searchMode == 1) "Search effect text" else "Search cards (name)") }, leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Filled.Close, "Delete") } }
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(searchMode == 0, { searchMode = 0 }, { Text("Name") })
            FilterChip(searchMode == 1, { searchMode = 1 }, { Text("Effect text") })
            FilterMenu("Set", setSel,
                sets.map { it.optString("name") to it.optString("uuid") }) { setSel = it }
            FilterMenu("Type", typeSel, opts("type")) { typeSel = it }
            FilterMenu("Element", elementSel, opts("element")) { elementSel = it }
            FilterMenu("Class", classSel, opts("class")) { classSel = it }
            if (setSel != null || typeSel != null || elementSel != null || classSel != null)
                AssistChip({ setSel = null; typeSel = null; elementSel = null; classSel = null }, { Text("Reset filter") })
        }
        error?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(it, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                TextButton({ scope.launch { fetch(if (results.isEmpty()) 1 else page + 1) } }) { Text("Try again") }
            }
        }
        if (!loading && error == null) Text("${results.size} / $total cards", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))

        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = LocalBottomInset.current), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(results) { c -> CardRow(c, highlight = if (searchMode == 1) query.trim() else null) { detail = c } }
            // skeleton rows: first load (8) or while fetching the next page (3)
            if (loading) items(if (results.isEmpty()) 8 else 3) { Column { CardRowSkeleton(); HorizontalDivider() } }
            if (!loading && !hasMore && results.isNotEmpty()) item {
                Text("All cards loaded.", Modifier.fillMaxWidth().padding(16.dp), style = MaterialTheme.typography.labelMedium)
            }
            if (!loading && results.isEmpty() && error == null) item {
                Text("No cards found.", Modifier.padding(16.dp))
            }
        }
    }

    if (wide) {
        // tablet: detail pane next to the list
        Box(Modifier.weight(0.58f).fillMaxHeight().statusBarsPadding().padding(end = 8.dp, top = 8.dp, bottom = 8.dp)
            .glass(RoundedCornerShape(24.dp), 0.10f)) {
            val d = detail
            if (d != null) CardDetailBody(d, options, { detail = null }, topInset = false)
            else Text("Select a card", Modifier.align(Alignment.Center))
        }
    }
    }

    if (!wide) detail?.let { CardDetail(it, options) { detail = null } }
}

@Composable
private fun FilterMenu(label: String, selected: String?, options: List<Pair<String, String>>, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selected != null, onClick = { open = true },
            label = { Text(options.firstOrNull { it.second == selected }?.first ?: label, maxLines = 1) },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, null) }
        )
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("All") }, { onPick(null); open = false })
            options.forEach { (t, v) -> DropdownMenuItem({ Text(t) }, { onPick(v); open = false }) }
        }
    }
}

@Composable
private fun CardRow(c: JSONObject, highlight: String? = null, onClick: () -> Unit) {
    Column {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CachedThumb(c.thumb(), Modifier.width(64.dp).height(90.dp))
        Column(Modifier.weight(1f)) {
            val flip = (c.optJSONArray("result_editions") ?: c.optJSONArray("editions"))?.optJSONObject(0)?.optJSONArray("other_orientations")?.length()?.let { it > 0 } == true
            Text(c.optString("name") + if (flip) "  ⇄" else "", fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(listOf(c.typeLine(), c.elementsLine()).filter { it.isNotBlank() }.joinToString(" • "),
                style = MaterialTheme.typography.bodySmall, maxLines = 2)
            Text(c.statLine(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            Text(effectSnippet(c.str("effect_raw"), highlight), style = MaterialTheme.typography.bodySmall,
                maxLines = if (highlight.isNullOrBlank()) 2 else 3, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f))
        }
    }
    HorizontalDivider()
    }
}

/** Full-screen card detail (also used by the deck builder). */
@Composable
fun CardDetail(c: JSONObject, options: JSONObject?, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF0B1220), contentColor = Color(0xFFF1F4FF)) {
            CardDetailBody(c, options, onDismiss, topInset = true)
        }
    }
}

@Composable
private fun CardDetailBody(c: JSONObject, options: JSONObject?, onDismiss: () -> Unit, topInset: Boolean) {
    val editions = (c.optJSONArray("result_editions") ?: c.optJSONArray("editions"))?.objs().orEmpty()
    var edIdx by remember(c) { mutableIntStateOf(0) }
    var faceIdx by remember(c) { mutableIntStateOf(0) }       // 0 = front, 1.. = other orientations
    var lastBack by remember(c) { mutableIntStateOf(1) }
    val rarity = remember(options) {
        options?.optJSONArray("rarity")?.objs().orEmpty().associate { it.optInt("value") to it.optString("display", it.optString("text")) }
    }
    val ed = editions.getOrNull(edIdx)
    // Every orientation the API reports for this edition (works for any double/multi-sided card, present or future).
    val faces: List<Pair<JSONObject, String?>> = remember(c, edIdx) {
        val list = mutableListOf<Pair<JSONObject, String?>>(c to imgUrl(ed?.str("image")))
        ed?.optJSONArray("other_orientations")?.objs().orEmpty().forEach { o ->
            list += o to imgUrl(o.optJSONObject("edition")?.str("image"))
        }
        list
    }
    val idx = faceIdx.coerceIn(0, faces.size - 1)
    val face: JSONObject = faces[idx].first
    val rot by animateFloatAsState(if (idx == 0) 0f else 180f, tween(550, easing = FastOutSlowInEasing), label = "flip")
    val shown = if (rot <= 90f) 0 else lastBack.coerceIn(1, maxOf(1, faces.size - 1))

    run {
        run {
            Column(Modifier.fillMaxSize().then(if (topInset) Modifier.statusBarsPadding() else Modifier)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
                    IconButton(onDismiss) { Icon(Icons.Filled.ArrowBack, "Close") }
                    Text(face.optString("name"), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1)
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // image with a 3D flip
                    Box(Modifier.fillMaxWidth().height(380.dp).graphicsLayer { rotationY = rot; cameraDistance = 14f * density }, contentAlignment = Alignment.Center) {
                        AsyncImage(
                            model = faces.getOrNull(shown)?.second, contentDescription = faces.getOrNull(shown)?.first?.optString("name"),
                            modifier = Modifier.fillMaxSize().then(if (shown == 0) Modifier else Modifier.graphicsLayer { rotationY = 180f }),
                            contentScale = ContentScale.Fit
                        )
                    }

                    // flip controls live right under the image, so nothing needs scrolling back up
                    if (faces.size == 2) {
                        val target = if (idx == 0) 1 else 0
                        FilledTonalButton({ if (target != 0) lastBack = target; faceIdx = target }, Modifier.fillMaxWidth()) {
                            Icon(Icons.Filled.Refresh, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Flip to ${faces[target].first.optString("name")}")
                        }
                    } else if (faces.size > 2) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            faces.forEachIndexed { i, f ->
                                FilterChip(i == idx, { if (i != 0) lastBack = i; faceIdx = i }, { Text(f.first.optString("name"), maxLines = 1) })
                            }
                        }
                    }
                    if (editions.size > 1) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            editions.forEachIndexed { i, e ->
                                val s = e.optJSONObject("set")
                                FilterChip(i == edIdx, { edIdx = i; faceIdx = 0 }, { Text("${s?.optString("prefix") ?: ""} ${e.optString("collector_number")}".trim()) })
                            }
                        }
                    }

                    Text(listOf(face.typeLine(), face.elementsLine()).filter { it.isNotBlank() }.joinToString(" • "), style = MaterialTheme.typography.bodyMedium)
                    Text(face.statLine(), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)

                    val effect = face.str("effect_raw")
                    if (effect.isNotBlank()) Text(effect, style = MaterialTheme.typography.bodyMedium)
                    val flavor = face.str("flavor")
                    if (flavor.isNotBlank()) Text(flavor, fontStyle = FontStyle.Italic, style = MaterialTheme.typography.bodySmall)

                    val rules = (face.optJSONArray("rule") ?: c.optJSONArray("rule"))?.objs().orEmpty()
                    if (rules.isNotEmpty()) {
                        Text("Ruling / Errata", style = MaterialTheme.typography.titleSmall)
                        rules.forEach { r ->
                            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                                Column(Modifier.padding(10.dp)) {
                                    val t = r.str("title")
                                    if (t.isNotBlank()) Text(t, fontWeight = FontWeight.SemiBold)
                                    Text(r.str("description"), style = MaterialTheme.typography.bodySmall)
                                    Text(r.str("date_added"), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }

                    c.optJSONObject("legality")?.let { lg ->
                        val items = lg.keys().asSequence().map { k -> "${k.pretty()}: limit ${lg.opt(k)}" }.toList()
                        if (items.isNotEmpty()) {
                            Text("Legality", style = MaterialTheme.typography.titleSmall)
                            Text(items.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    if (editions.isNotEmpty()) {
                        Text("Editions", style = MaterialTheme.typography.titleSmall)
                        editions.forEachIndexed { i, e ->
                            val s = e.optJSONObject("set")
                            val rr = rarity[e.optInt("rarity", -1)] ?: ""
                            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Text("${s?.optString("prefix") ?: ""} ${e.optString("collector_number")}  $rr".trim(),
                                    fontWeight = if (i == edIdx) FontWeight.Bold else FontWeight.Normal)
                                Text(listOfNotNull(s?.optString("name"), e.str("illustrator").takeIf { it.isNotBlank() }?.let { "Art: $it" })
                                    .joinToString(" • "), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    val refs = c.optJSONArray("references")?.objs().orEmpty()
                    if (refs.isNotEmpty()) {
                        Text("Related", style = MaterialTheme.typography.titleSmall)
                        Text(refs.joinToString(", ") { "${it.optString("name")} (${it.optString("kind").pretty()})" }, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
