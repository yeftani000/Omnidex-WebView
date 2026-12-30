package com.example.omnidex

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

// ------------------------------------------------------------------ model
data class DeckEntry(val name: String, val section: String, val count: Int, val image: String? = null, val champion: Boolean = false)
data class Deck(val id: String, val name: String, val format: String, val entries: List<DeckEntry>)

val DECK_SECTIONS = listOf("main", "material", "sideboard")

/** Same text format the Omnidex decklist validator accepts: "# main", "4 Card Name", blank line, "# material", ... */
fun Deck.toText(): String = DECK_SECTIONS.mapNotNull { sec ->
    val l = entries.filter { it.section == sec && it.count > 0 }
    if (l.isEmpty()) null else "# $sec\n" + l.joinToString("\n") { "${it.count} ${it.name}" }
}.joinToString("\n\n")

fun parseDeckText(text: String): List<DeckEntry> {
    var sec = "main"
    val out = mutableListOf<DeckEntry>()
    val line = Regex("""^(\d+)\s*[xX]?\s+(.+)$""")
    for (raw in text.lines()) {
        val l = raw.trim()
        if (l.isEmpty()) continue
        if (l.startsWith("#")) {
            val h = l.trimStart('#').trim().lowercase()
            sec = when { h.startsWith("mat") -> "material"; h.startsWith("side") -> "sideboard"; else -> "main" }
            continue
        }
        val m = line.find(l) ?: continue
        out += DeckEntry(m.groupValues[2].trim(), sec, m.groupValues[1].toInt())
    }
    return out.groupBy { it.section to it.name.lowercase() }.map { (_, v) -> v.first().copy(count = v.sumOf { it.count }) }
}

private fun cardImage(c: JSONObject): String? {
    val eds = (c.optJSONArray("result_editions") ?: c.optJSONArray("editions"))?.objs().orEmpty()
    val e = eds.firstOrNull() ?: return null
    if (e.isNull("image")) return null
    val p = e.optString("image")
    return if (p.isBlank()) null else if (p.startsWith("http")) p else "https://api.gatcg.com$p"
}

private fun cardTypes(c: JSONObject): List<String> = c.optJSONArray("types")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

/** Looks up a card image by name (for imported decks); remembers results for the session. */
object CardLookup {
    private val cards = ConcurrentHashMap<String, JSONObject>()
    /** Full card JSON by (exact) name, for opening the detail view from a deck row. */
    suspend fun card(name: String): JSONObject? {
        cards[name.lowercase()]?.let { return it }
        return try {
            val data = Api.cardsPage(listOf("name" to name, "page_size" to "5")).optJSONArray("data")?.objs().orEmpty()
            (data.firstOrNull { it.optString("name").equals(name, true) } ?: data.firstOrNull())?.also { cards[name.lowercase()] = it }
        } catch (e: Exception) { null }
    }

    private val cache = ConcurrentHashMap<String, String>()   // "" = looked up, none found
    suspend fun image(name: String): String? {
        cache[name]?.let { return it.ifEmpty { null } }
        val url = try {
            val data = Api.cardsPage(listOf("name" to name, "page_size" to "5")).optJSONArray("data")?.objs().orEmpty()
            (data.firstOrNull { it.optString("name").equals(name, true) } ?: data.firstOrNull())?.let { cardImage(it) }
        } catch (e: Exception) { return null }
        cache[name] = url ?: ""
        return url
    }
}

// ------------------------------------------------------------------ storage
class DeckStore(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("omnidex", 0)
    val decks = mutableStateListOf<Deck>()
    var currentId by mutableStateOf<String?>(null)

    init {
        runCatching {
            JSONArray(prefs.getString("decks_v1", "[]")).objs().forEach { d ->
                decks += Deck(
                    d.getString("id"), d.getString("name"), d.optString("format", "STANDARD"),
                    d.optJSONArray("entries")?.objs().orEmpty().map {
                        DeckEntry(it.getString("n"), it.getString("s"), it.getInt("c"), if (it.isNull("i")) null else it.optString("i"), it.optBoolean("ch"))
                    }
                )
            }
        }
        currentId = prefs.getString("deck_current", null)
        if (decks.isEmpty()) create("My deck")
    }

    val current: Deck get() = decks.firstOrNull { it.id == currentId } ?: decks.first()

    private fun save() {
        val a = JSONArray()
        decks.forEach { d ->
            a.put(JSONObject().put("id", d.id).put("name", d.name).put("format", d.format).put("entries", JSONArray().also { arr ->
                d.entries.forEach { e -> arr.put(JSONObject().put("n", e.name).put("s", e.section).put("c", e.count).put("i", e.image ?: JSONObject.NULL).put("ch", e.champion)) }
            }))
        }
        prefs.edit().putString("decks_v1", a.toString()).putString("deck_current", currentId).apply()
    }

    fun select(id: String) { currentId = id; save() }
    fun create(name: String) { val d = Deck(UUID.randomUUID().toString(), name, "STANDARD", emptyList()); decks += d; currentId = d.id; save() }
    fun delete(id: String) {
        decks.removeAll { it.id == id }
        if (decks.isEmpty()) create("My deck") else if (currentId == id) currentId = decks.first().id
        save()
    }
    fun update(f: (Deck) -> Deck) {
        val i = decks.indexOfFirst { it.id == current.id }
        if (i >= 0) { decks[i] = f(decks[i]); save() }
    }

    fun add(name: String, section: String, image: String?, champion: Boolean, n: Int = 1) = update { d ->
        val ex = d.entries.firstOrNull { it.name.equals(name, true) && it.section == section }
        d.copy(entries = if (ex != null) d.entries.map { if (it.same(ex)) it.copy(count = it.count + n) else it }
        else d.entries + DeckEntry(name, section, n, image, champion))
    }
    private fun DeckEntry.same(o: DeckEntry) = section == o.section && name.equals(o.name, true)
    fun setCount(e: DeckEntry, n: Int) = update { d ->
        d.copy(entries = if (n <= 0) d.entries.filter { !it.same(e) } else d.entries.map { if (it.same(e)) it.copy(count = n) else it })
    }
    fun move(e: DeckEntry, section: String) = update { d ->
        val rest = d.entries.filter { !it.same(e) }
        val ex = rest.firstOrNull { it.name.equals(e.name, true) && it.section == section }
        d.copy(entries = if (ex != null) rest.map { if (it.same(ex)) it.copy(count = it.count + e.count) else it } else rest + e.copy(section = section))
    }
}

// ------------------------------------------------------------------ UI
private fun toast(ctx: Context, m: String) = Toast.makeText(ctx, Lang.t(m), Toast.LENGTH_SHORT).show()
private fun sectionTitle(s: String) = when (s) { "main" -> "Main deck"; "material" -> "Material deck"; else -> "Sideboard" }

@Composable
fun DeckBuilderScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { DeckStore(ctx) }
    val deck = store.current
    val wide = isWide()
    var addMode by remember { mutableStateOf(false) }         // phone: toggle between deck list and card search
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }   // new | rename | delete | import
    var validation by remember { mutableStateOf<String?>(null) }
    var validating by remember { mutableStateOf(false) }
    val text = deck.toText()
    var detail by remember { mutableStateOf<JSONObject?>(null) }          // card detail dialog
    var options by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(Unit) { options = cardOptionsCached() }
    val openByName: (String) -> Unit = { n ->
        scope.launch { CardLookup.card(n)?.let { detail = it } ?: toast(ctx, "Card not found.") }
    }

    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            try { ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }; toast(ctx, "Deck saved.") }
            catch (e: Exception) { toast(ctx, "Failed to save: ${e.message}") }
        }
    }
    var importText by remember { mutableStateOf("") }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { importText = ctx.contentResolver.openInputStream(uri)?.use { String(it.readBytes()) }.orEmpty() }
            catch (e: Exception) { toast(ctx, "Failed to read file: ${e.message}") }
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // ---- deck picker + actions
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                OutlinedButton({ menu = true }, Modifier.fillMaxWidth()) {
                    Text(deck.name, maxLines = 1, modifier = Modifier.weight(1f))
                    Icon(Icons.Filled.ArrowDropDown, null)
                }
                DropdownMenu(menu, { menu = false }) {
                    store.decks.forEach { d -> DropdownMenuItem({ Text(d.name) }, { store.select(d.id); menu = false }) }
                    HorizontalDivider()
                    DropdownMenuItem({ Text("New deck") }, { dialog = "new"; menu = false })
                    DropdownMenuItem({ Text("Rename") }, { dialog = "rename"; menu = false })
                    DropdownMenuItem({ Text("Delete") }, { dialog = "delete"; menu = false })
                }
            }
            listOf("STANDARD", "DRAFT", "PANTHEON").forEach { f ->
                FilterChip(deck.format == f, { store.update { it.copy(format = f) } }, { Text(f.lowercase().replaceFirstChar { c -> c.uppercase() }) })
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AssistChip({
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(deck.name, text))
                toast(ctx, "Decklist copied.")
            }, { Text("Copy") })
            AssistChip({
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"; putExtra(Intent.EXTRA_SUBJECT, deck.name); putExtra(Intent.EXTRA_TEXT, text)
                }, null))
            }, { Text("Share") })
            AssistChip({ saveFile.launch(deck.name.replace(Regex("""[^\w\- ]"""), "_") + ".txt") }, { Text("Save file") })
            AssistChip({ importText = ""; dialog = "import" }, { Text("Import") })
            AssistChip({
                if (!validating) scope.launch {
                    validating = true
                    validation = try {
                        val r = Api.validate(text, deck.format)
                        if (r.getBoolean("valid")) "✅ Valid" else "❌ Invalid:\n" + r.getJSONArray("errors").objs().joinToString("\n") {
                            "${it.getString("code")} [${it.optString("deck")}] ${it.optString("card")} ${it.optString("message")}".trim()
                        }
                    } catch (e: Exception) { e.message ?: "Error" }
                    validating = false
                }
            }, { Text(if (validating) "Validating…" else "Validate") })
        }

        validation?.let { v ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.Top) {
                    Text(v, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton({ validation = null }) { Text("Close") }
                }
            }
        }

        val total = deck.entries.sumOf { it.count }
        if (wide) {
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DeckPane(store, deck, Modifier.weight(0.55f).fillMaxHeight(), onOpen = openByName)
                AddCardsPane(store, deck, Modifier.weight(0.45f).fillMaxHeight(), onOpenCard = { detail = it })
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!addMode, { addMode = false }, { Text("Deck ($total)") })
                FilterChip(addMode, { addMode = true }, { Text("Add cards") })
            }
            if (addMode) AddCardsPane(store, deck, Modifier.weight(1f).fillMaxWidth(), onOpenCard = { detail = it })
            else DeckPane(store, deck, Modifier.weight(1f).fillMaxWidth(), onAddCards = { addMode = true }, onOpen = openByName)
        }
    }

    detail?.let { CardDetail(it, options) { detail = null } }

    // ---- dialogs
    when (dialog) {
        "new" -> NameDialog("New deck", "", { dialog = null }) { n -> store.create(n.ifBlank { "My deck" }); dialog = null; addMode = true }
        "rename" -> NameDialog("Rename", deck.name, { dialog = null }) { n -> store.update { it.copy(name = n.ifBlank { it.name }) }; dialog = null }
        "delete" -> AlertDialog(
            onDismissRequest = { dialog = null }, title = { Text("Delete") }, text = { Text(deck.name) },
            confirmButton = { TextButton({ store.delete(deck.id); dialog = null }) { Text("Delete") } },
            dismissButton = { TextButton({ dialog = null }) { Text("Cancel") } })
        "import" -> AlertDialog(
            onDismissRequest = { dialog = null }, title = { Text("Import decklist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(importText, { importText = it }, Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 260.dp),
                        label = { Text("Paste decklist (# main, # material, ...)") })
                    OutlinedButton({ openFile.launch(arrayOf("text/*", "*/*")) }) { Text("From file…") }
                }
            },
            confirmButton = {
                Row {
                    TextButton({
                        val parsed = parseDeckText(importText)
                        store.update { it.copy(entries = (it.entries + parsed).groupBy { e -> e.section to e.name.lowercase() }
                            .map { (_, v) -> v.first().copy(count = v.sumOf { x -> x.count }) }) }
                        dialog = null
                    }) { Text("Merge") }
                    TextButton({ store.update { it.copy(entries = parseDeckText(importText)) }; dialog = null }) { Text("Replace") }
                }
            },
            dismissButton = { TextButton({ dialog = null }) { Text("Cancel") } })
    }
}

@Composable
private fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(v, { v = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton({ onOk(v.trim()) }) { Text("OK") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun DeckPane(store: DeckStore, deck: Deck, modifier: Modifier, onAddCards: (() -> Unit)? = null, onOpen: (String) -> Unit) {
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = LocalBottomInset.current), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (deck.entries.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("The deck is empty. Search cards and add them, or import a decklist.", style = MaterialTheme.typography.bodyMedium)
                if (onAddCards != null) Button(onAddCards) { Text("Add cards") }
            }
        }
        DECK_SECTIONS.forEach { sec ->
            val list = deck.entries.filter { it.section == sec }
            if (list.isNotEmpty()) {
                item { Text("${sectionTitle(sec)} (${list.sumOf { it.count }})", style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)) }
                items(list) { e -> EntryRow(e, store, onOpen) }
            }
        }
    }
}

@Composable
private fun EntryRow(e: DeckEntry, store: DeckStore, onOpen: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val img by produceState(e.image, e.name) { value = e.image ?: CardLookup.image(e.name) }
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CachedThumb(img, Modifier.width(36.dp).height(50.dp).clickable { onOpen(e.name) })
        Text(e.name, Modifier.weight(1f).clickable { onOpen(e.name) }, maxLines = 2)
        TextButton({ store.setCount(e, e.count - 1) }, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(36.dp)) { Text("−") }
        Text("${e.count}", fontWeight = FontWeight.Bold)
        TextButton({ store.setCount(e, e.count + 1) }, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(36.dp)) { Text("+") }
        Box {
            IconButton({ open = true }, Modifier.size(36.dp)) { Icon(Icons.Filled.MoreVert, "More") }
            DropdownMenu(open, { open = false }) {
                DECK_SECTIONS.filter { it != e.section }.forEach { s ->
                    DropdownMenuItem({ Text("Move to ${sectionTitle(s)}") }, { store.move(e, s); open = false })
                }
                DropdownMenuItem({ Text("Remove") }, { store.setCount(e, 0); open = false })
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun AddCardsPane(store: DeckStore, deck: Deck, modifier: Modifier, onOpenCard: (JSONObject) -> Unit) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    val results = remember { mutableStateListOf<JSONObject>() }
    var loading by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(1) }
    var error by remember { mutableStateOf<String?>(null) }
    var mode by remember { mutableIntStateOf(0) }   // 0 = name, 1 = effect text

    suspend fun fetch(p: Int, q: String) {
        loading = true; error = null
        try {
            val params = mutableListOf("page" to p.toString(), "page_size" to "25", "sort" to "name")
            if (q.isNotBlank()) params += (if (mode == 1) "effect" else "name") to q.trim()
            val root = Api.cardsPage(params)
            if (p == 1) results.clear()
            results.addAll(root.optJSONArray("data")?.objs().orEmpty())
            page = p; hasMore = root.optBoolean("has_more", false)
        } catch (e: Exception) { error = "Failed to load cards: ${e.message}" }
        loading = false
    }
    LaunchedEffect(query, mode) { delay(250); fetch(1, query) }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(if (mode == 1) "Search effect text" else "Search cards (name)") }, leadingIcon = { Icon(Icons.Filled.Search, null) })
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(mode == 0, { mode = 0 }, { Text("Name") })
            FilterChip(mode == 1, { mode = 1 }, { Text("Effect text") })
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (loading && results.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = LocalBottomInset.current)) {
            items(results) { c ->
                val name = c.optString("name")
                val champion = cardTypes(c).any { it.equals("CHAMPION", true) }
                val img = cardImage(c)
                val inDeck = deck.entries.filter { it.name.equals(name, true) }.sumOf { it.count }
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Row(Modifier.clickable { onOpenCard(c) }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        CachedThumb(img, Modifier.width(40.dp).height(56.dp))
                        Column(Modifier.weight(1f)) {
                            Text(name, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(cardTypes(c).joinToString(" • ") { it.lowercase().replaceFirstChar { x -> x.uppercase() } },
                                style = MaterialTheme.typography.bodySmall, maxLines = 1)
                            if (inDeck > 0) Text("In deck: $inDeck", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DECK_SECTIONS.forEach { s ->
                            val isDefault = s == (if (champion) "material" else "main")
                            val label = "+ " + when (s) { "main" -> "Main"; "material" -> "Material"; else -> "Side" }
                            if (isDefault) Button({ store.add(name, s, img, champion) }, Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) { Text(label) }
                            else OutlinedButton({ store.add(name, s, img, champion) }, Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) { Text(label) }
                        }
                    }
                }
                HorizontalDivider()
            }
            if (hasMore) item {
                Button({ scope.launch { fetch(page + 1, query) } }, Modifier.fillMaxWidth().padding(8.dp), enabled = !loading) {
                    Text(if (loading) "Loading…" else "Load more")
                }
            }
        }
    }
}
