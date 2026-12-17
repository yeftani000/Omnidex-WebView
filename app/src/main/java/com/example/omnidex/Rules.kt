package com.example.omnidex

import android.app.Activity
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import java.io.File
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

const val RULES_BASE = "https://rules.gatcg.com/"
const val RULES_CHANGELOG = RULES_BASE + "changelog.md"

data class RuleEntry(val title: String, val url: String, val depth: Int, val desc: String?)
data class UpdateStatus(val latest: String?, val changed: Boolean)

// ============================================================ repository
class RulesRepo(ctx: Context) {
    private val dir = File(ctx.filesDir, "rules").apply { mkdirs() }
    private val prefs = ctx.getSharedPreferences("omnidex", 0)
    private val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()

    private fun fileFor(url: String) =
        File(dir, url.substringBefore('#').removePrefix(RULES_BASE).replace('/', '_').ifEmpty { "index" })

    private fun download(url: String): String {
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw Exception("HTTP ${r.code}")
            return r.body?.string().orEmpty()
        }
    }

    /** Page markdown. Uses cache when fresh (<12h) unless [force]; falls back to cache when offline. */
    suspend fun page(url: String, force: Boolean = false): String = withContext(Dispatchers.IO) {
        val f = fileFor(url)
        val fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < 12 * 3600_000L
        if (fresh && !force) return@withContext f.readText()
        try {
            val t = download(url.substringBefore('#'))
            f.writeText(t); t
        } catch (e: Exception) {
            if (f.exists()) f.readText() else throw e
        }
    }

    suspend fun index(force: Boolean = false): List<RuleEntry> =
        parseIndex(page(RULES_BASE + "llms.txt", force))

    fun parseIndex(txt: String): List<RuleEntry> {
        val re = Regex("""^(\s*)- \[(.+?)]\((\S+?)\)(?::\s*(.*))?$""")
        return txt.lines().mapNotNull { line ->
            re.find(line)?.let { m ->
                RuleEntry(m.groupValues[2].trim(), m.groupValues[3], m.groupValues[1].length / 2, m.groupValues[4].ifBlank { null })
            }
        }
    }

    /** Checks the live changelog; if the newest entry changed, wipes cached pages so rules are re-downloaded. */
    suspend fun checkUpdates(): UpdateStatus = withContext(Dispatchers.IO) {
        try {
            val t = download(RULES_CHANGELOG)
            fileFor(RULES_CHANGELOG).writeText(t)
            val latest = parseChangelog(t).firstOrNull()?.first
            val old = prefs.getString("rules_latest", null)
            val changed = latest != null && old != null && latest != old
            if (latest != null && latest != old) {
                dir.listFiles()?.filter { !it.name.startsWith("changelog") }?.forEach { it.delete() }
                prefs.edit().putString("rules_latest", latest).apply()
            }
            UpdateStatus(latest, changed)
        } catch (e: Exception) {
            UpdateStatus(prefs.getString("rules_latest", null), false)
        }
    }

    fun cachedLatest(): String? = prefs.getString("rules_latest", null)

    fun parseChangelog(md: String): List<Pair<String, String>> {
        val date = Regex("""^(January|February|March|April|May|June|July|August|September|October|November|December)\s+\d{1,2}(st|nd|rd|th),\s+\d{4}.*""")
        val out = mutableListOf<Pair<String, String>>()
        var cur: String? = null
        val body = StringBuilder()
        for (raw in md.lines()) {
            val line = raw.trim()
            if (date.matches(line)) {
                cur?.let { out += it to body.toString() }
                cur = line; body.clear()
            } else if (cur != null) {
                if (line == "***" || line == "# Agent Instructions") break
                body.appendLine(raw)
            }
        }
        cur?.let { out += it to body.toString() }
        return out
    }

    /** Downloads every page for offline use + full-text search. */
    suspend fun downloadAll(onProgress: (Int, Int) -> Unit) = coroutineScope {
        val items = index(true).filter { it.url.endsWith(".md") }
        val sem = Semaphore(4)
        var done = 0
        items.map { e ->
            async(Dispatchers.IO) {
                sem.withPermit { runCatching { page(e.url, true) } }
                synchronized(this@RulesRepo) { done++; onProgress(done, items.size) }
            }
        }.awaitAll()
    }

    /** Full-text search over cached pages. */
    suspend fun searchCached(q: String, entries: List<RuleEntry>): List<Triple<RuleEntry, String, Int>> =
        withContext(Dispatchers.Default) {
            val needle = q.trim().lowercase()
            if (needle.length < 2) return@withContext emptyList()
            val res = mutableListOf<Triple<RuleEntry, String, Int>>()
            for (e in entries) {
                val f = fileFor(e.url)
                if (!f.exists()) continue
                val lines = f.readLines()
                lines.forEachIndexed { i, l ->
                    if (res.size < 80 && l.lowercase().contains(needle))
                        res += Triple(e, l.trim().replace(Regex("""[*_`\\]"""), "").take(160), i)
                }
            }
            res
        }

    fun cachedCount() = dir.listFiles()?.size ?: 0
}

// ============================================================ markdown
sealed interface Md
data class MdHeading(val level: Int, val text: String, val slug: String) : Md
data class MdItem(val text: String, val depth: Int, val marker: String?) : Md
data class MdHint(val style: String, val text: String) : Md
data class MdCode(val text: String) : Md
object MdRule : Md

fun slugify(s: String) = s.lowercase().replace(Regex("""[^a-z0-9]+"""), "-").trim('-')

private fun letter(n: Int) = if (n in 1..26) ('a' + (n - 1)).toString() else n.toString()
private fun roman(n: Int): String {
    val m = listOf(10 to "x", 9 to "ix", 5 to "v", 4 to "iv", 1 to "i")
    var x = n; val sb = StringBuilder()
    for ((v, s) in m) while (x >= v) { sb.append(s); x -= v }
    return sb.toString()
}

fun cleanInline(s: String) = s.replace("&#x20;", " ").replace(Regex("""<br\s*/?>"""), " ").replace("\\\\", "")
    .replace(Regex("""!\[[^\]]*]\([^)]*\)"""), "").trimEnd('\\').trim()

fun parseMarkdown(src: String, promoteDates: Boolean = false): List<Md> {
    var text = src
    val cut = text.indexOf("# Agent Instructions")
    if (cut >= 0) text = text.substring(0, cut).trimEnd().removeSuffix("---")
    val dateRe = Regex("""^(January|February|March|April|May|June|July|August|September|October|November|December)\s+\d{1,2}(st|nd|rd|th),\s+\d{4}.{0,30}$""")
    val out = mutableListOf<Md>()
    val stack = mutableListOf<Int>()
    var inCode = false; val code = StringBuilder()
    var hint: StringBuilder? = null; var hintStyle = "info"
    var last: MdItem? = null
    fun flushLast() { last?.let { out += it }; last = null }

    for (raw in text.lines()) {
        val line = raw.trimEnd()
        if (line.trim().startsWith("```")) {
            if (inCode) { out += MdCode(code.toString().trimEnd()); code.clear() }
            else flushLast()
            inCode = !inCode; continue
        }
        if (inCode) { code.appendLine(raw); continue }
        val t = line.trim()
        if (t.startsWith("{% hint")) {
            flushLast(); hint = StringBuilder()
            hintStyle = Regex("""style="(\w+)"""").find(t)?.groupValues?.get(1) ?: "info"; continue
        }
        if (t.startsWith("{% endhint")) { hint?.let { out += MdHint(hintStyle, it.toString().trim()) }; hint = null; continue }
        if (t.startsWith("{%")) continue
        if (hint != null) { hint.appendLine(cleanInline(t)); continue }
        if (t.startsWith("> For the complete documentation index")) continue
        if (t.startsWith("<figure") || t.startsWith("</figure") || t.startsWith("<img") || t.startsWith("<figcaption")) continue
        if (t.isEmpty()) { flushLast(); continue }
        if (t == "---" || t == "***") { flushLast(); out += MdRule; continue }

        val hm = Regex("""^(#{1,6})\s+(.*)""").find(t)
        if (hm != null) {
            flushLast(); stack.clear()
            val h = cleanInline(hm.groupValues[2]).replace("**", "")
            out += MdHeading(hm.groupValues[1].length, h, slugify(h))
            continue
        }

        if (promoteDates && dateRe.matches(t)) { flushLast(); out += MdHeading(3, cleanInline(t), slugify(t)); continue }

        if (t.startsWith("|")) {
            flushLast()
            if (!t.matches(Regex("""^\|[\s:|-]+\|?$"""))) out += MdItem(t.trim('|').split('|').joinToString("  |  ") { it.trim() }, 0, null)
            continue
        }

        val lm = Regex("""^(\s*)(\d+)\.\s+(.*)""").find(line) ?: Regex("""^(\s*)([-*+])\s+(.*)""").find(line)
        if (lm != null) {
            flushLast()
            val indent = lm.groupValues[1].length
            while (stack.isNotEmpty() && stack.last() > indent) stack.removeAt(stack.size - 1)
            if (stack.isEmpty() || stack.last() < indent) stack.add(indent)
            val depth = stack.size - 1
            val mk = lm.groupValues[2]
            val marker = mk.toIntOrNull()?.let { n ->
                when (depth) { 0 -> "$n."; 1 -> letter(n) + "."; 2 -> roman(n) + "."; else -> "$n." }
            } ?: "•"
            last = MdItem(cleanInline(lm.groupValues[3]), depth, marker)
            continue
        }
        // continuation / paragraph
        val prev = last
        if (prev != null && line.startsWith(" ")) last = prev.copy(text = prev.text + " " + cleanInline(t))
        else if (prev != null && prev.marker == null) last = prev.copy(text = prev.text + " " + cleanInline(t))
        else { flushLast(); last = MdItem(cleanInline(t.removePrefix("> ")), 0, null) }
    }
    flushLast()
    return out
}

fun inlineMd(s: String, linkColor: Color, codeBg: Color, onLink: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    fun emit(text: String) {
        var i = 0
        val sb = StringBuilder()
        fun flush() { if (sb.isNotEmpty()) { append(sb.toString()); sb.clear() } }
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) { sb.append(text[i + 1]); i += 2; continue }
            if (text.startsWith("**", i)) {
                val e = text.indexOf("**", i + 2)
                if (e > 0) { flush(); withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { emit(text.substring(i + 2, e)) }; i = e + 2; continue }
            }
            if (text.startsWith("~~", i)) {
                val e = text.indexOf("~~", i + 2)
                if (e > 0) { flush(); withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { emit(text.substring(i + 2, e)) }; i = e + 2; continue }
            }
            if (c == '`') {
                val e = text.indexOf('`', i + 1)
                if (e > 0) { flush(); withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg)) { append(text.substring(i + 1, e)) }; i = e + 1; continue }
            }
            if (c == '*' && i + 1 < text.length && !text[i + 1].isWhitespace()) {
                val e = text.indexOf('*', i + 1)
                if (e > 0) { flush(); withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { emit(text.substring(i + 1, e)) }; i = e + 1; continue }
            }
            if (c == '[') {
                val m = Regex("""\[((?:[^\[\]]|\[[^\]]*])*)]\(([^)\s]+)(?:\s+"[^"]*")?\)""").matchAt(text, i)
                if (m != null) {
                    flush()
                    val url = m.groupValues[2]
                    withLink(LinkAnnotation.Clickable(
                        tag = url,
                        styles = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                        linkInteractionListener = { onLink(url) }
                    )) { emit(m.groupValues[1]) }
                    i += m.value.length; continue
                }
            }
            sb.append(c); i++
        }
        flush()
    }
    emit(s)
}

// ============================================================ UI
private fun resolveRulesUrl(link: String, base: String): String? {
    val abs = try { URI(base.substringBefore('#')).resolve(link).toString() } catch (e: Exception) { return null }
    return abs
}

@Composable
fun RulesScreen() {
    val ctx = LocalContext.current
    val activity = ctx as Activity
    val repo = remember { RulesRepo(ctx) }
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<RuleEntry>>(emptyList()) }
    var status by remember { mutableStateOf<UpdateStatus?>(null) }
    var stack by remember { mutableStateOf(listOf<String>()) }   // page navigation stack
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Triple<RuleEntry, String, Int>>>(emptyList()) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var cachedPages by remember { mutableIntStateOf(repo.cachedCount()) }

    fun reload(force: Boolean) {
        scope.launch {
            error = null
            status = repo.checkUpdates()
            try { entries = repo.index(force || status?.changed == true) } catch (e: Exception) { error = "Failed to load the rules list: ${e.message}" }
            cachedPages = repo.cachedCount()
        }
    }
    LaunchedEffect(Unit) { reload(false) }
    LaunchedEffect(query, entries, cachedPages) { results = repo.searchCached(query, entries) }

    fun open(url: String) {
        val u = resolveRulesUrl(url, stack.lastOrNull() ?: RULES_BASE) ?: return
        val host = try { URI(u).host.orEmpty() } catch (e: Exception) { "" }
        val path = try { URI(u).path.orEmpty() } catch (e: Exception) { "" }
        if (host == "rules.gatcg.com" && !path.startsWith("/~gitbook")) {
            val frag = u.substringAfter('#', "")
            var p = u.substringBefore('#')
            if (path.isEmpty() || path == "/") p = RULES_CHANGELOG
            else if (!p.endsWith(".md")) p += ".md"
            stack = stack + (if (frag.isEmpty()) p else "$p#$frag")
        } else openCustomTab(activity, u)
    }

    BackHandler(enabled = stack.isNotEmpty()) { stack = stack.dropLast(1) }

    val current = stack.lastOrNull()
    val wide = isWide()
    val pageUi: @Composable () -> Unit = {
        current?.let {
            RulePage(repo, it, entries, onBack = { stack = stack.dropLast(1) }, onLink = { open(it) },
                focus = query.takeIf { q -> q.length >= 2 }, topInset = !wide)
        }
    }
    if (!wide && current != null) { pageUi(); return }

    val listUi: @Composable () -> Unit = {
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 12.dp + LocalBottomInset.current), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Comprehensive Rules", style = MaterialTheme.typography.titleLarge)
                    val latest = status?.latest ?: repo.cachedLatest()
                    Text(if (latest != null) "Last updated: $latest" else "Loading…", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary)
                }
                IconButton({ reload(true) }) { Icon(Icons.Filled.Refresh, "Reload") }
            }
            if (status?.changed == true) {
                Card(Modifier.fillMaxWidth().padding(top = 4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Text("New rules detected and updated (${status?.latest}). See the Changelog below.", Modifier.padding(12.dp))
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(top = 6.dp), singleLine = true,
                label = { Text("Search rules / keyword") }, leadingIcon = { Icon(Icons.Filled.Search, null) })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Offline: $cachedPages pages", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton({
                    scope.launch {
                        progress = 0 to 1
                        try { repo.downloadAll { d, t -> progress = d to t } } catch (e: Exception) { error = e.message }
                        progress = null; cachedPages = repo.cachedCount()
                    }
                }, enabled = progress == null) { Text("Download all") }
            }
            progress?.let { (d, t) -> LinearProgressIndicator(progress = { d / t.coerceAtLeast(1).toFloat() }, modifier = Modifier.fillMaxWidth()) }
        }

        if (query.length >= 2) {
            val titleHits = entries.filter { it.title.contains(query, true) }.take(15)
            if (titleHits.isNotEmpty()) item { Text("Titles", style = MaterialTheme.typography.titleSmall) }
            items(titleHits.size) { i -> RuleRow(titleHits[i], 0) { open(titleHits[i].url) } }
            item { Text("Text matches (${results.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
            if (results.isEmpty()) item { Text("No results in downloaded pages. Tap “Download all” for full-text search.", style = MaterialTheme.typography.bodySmall) }
            items(results.size) { i ->
                val (e, snip, _) = results[i]
                Column(Modifier.fillMaxWidth().clickable { open(e.url) }.padding(vertical = 6.dp)) {
                    Text(e.title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(snip, style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
            }
        } else {
            item {
                ElevatedCard(Modifier.fillMaxWidth().clickable { open(RULES_CHANGELOG) }) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Latest changelog / rulings", style = MaterialTheme.typography.titleMedium)
                        Text("Rule changes, errata and clarifications.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item {
                Text("Other official documents", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("TRG" to "https://trg.gatcg.com/", "IPG" to "https://ipg.gatcg.com/",
                        "Index" to "https://index.gatcg.com/", "Judge" to "https://jh.gatcg.com").forEach { (n, u) ->
                        AssistChip({ openCustomTab(activity, u) }, { Text(n) })
                    }
                }
            }
            items(entries.size) { i -> RuleRow(entries[i], entries[i].depth) { open(entries[i].url) } }
        }
    }
    }
    if (wide) {
        // tablet: table of contents on the left, page on the right
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(0.38f).fillMaxHeight()) { listUi() }
            Box(Modifier.weight(0.62f).fillMaxHeight().statusBarsPadding().padding(end = 8.dp, top = 8.dp, bottom = 8.dp)
                .glass(RoundedCornerShape(24.dp), 0.10f)) {
                if (current != null) pageUi() else Text("Select a rule page", Modifier.align(Alignment.Center))
            }
        }
    } else listUi()
}

@Composable
private fun RuleRow(e: RuleEntry, depth: Int, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = (depth * 14).dp, top = 6.dp, bottom = 6.dp)) {
        Text(e.title, fontWeight = if (depth == 0) FontWeight.SemiBold else FontWeight.Normal)
        e.desc?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)) }
    }
}

@Composable
fun RulePage(repo: RulesRepo, url: String, entries: List<RuleEntry>, onBack: () -> Unit, onLink: (String) -> Unit, focus: String?, topInset: Boolean = true) {
    val isChangelog = url.substringBefore('#').endsWith("changelog.md")
    val title = entries.firstOrNull { it.url == url.substringBefore('#') }?.title ?: if (isChangelog) "Changelog" else "Rules"
    var md by remember(url) { mutableStateOf<String?>(null) }
    var err by remember(url) { mutableStateOf<String?>(null) }
    LaunchedEffect(url) {
        try { md = repo.page(url.substringBefore('#')) } catch (e: Exception) { err = "Couldn't load the page (offline?): ${e.message}" }
    }
    val blocks = remember(md) { md?.let { parseMarkdown(it, promoteDates = isChangelog) } ?: emptyList() }
    val listState = rememberLazyListState()
    LaunchedEffect(blocks) {
        val frag = url.substringAfter('#', "")
        val target = when {
            frag.isNotEmpty() -> blocks.indexOfFirst { it is MdHeading && it.slug == frag }
            !focus.isNullOrBlank() -> blocks.indexOfFirst { (it as? MdItem)?.text?.contains(focus, true) == true }
            else -> -1
        }
        if (target >= 0) listState.scrollToItem(target)
    }
    val link = MaterialTheme.colorScheme.primary
    val codeBg = MaterialTheme.colorScheme.surfaceVariant

    Column(Modifier.fillMaxSize().then(if (topInset) Modifier.statusBarsPadding() else Modifier)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(onBack) { Icon(Icons.Filled.ArrowBack, "Back") }
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1)
        }
        if (md == null && err == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        err?.let { Text(it, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error) }
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 12.dp + LocalBottomInset.current), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(blocks) { _, b ->
                when (b) {
                    is MdHeading -> Text(b.text, style = when (b.level) {
                        1 -> MaterialTheme.typography.headlineSmall; 2 -> MaterialTheme.typography.titleLarge
                        3 -> MaterialTheme.typography.titleMedium; else -> MaterialTheme.typography.titleSmall
                    }, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp))
                    is MdItem -> Row(Modifier.padding(start = (b.depth * 16).dp)) {
                        if (b.marker != null) Text(b.marker + " ", color = MaterialTheme.colorScheme.primary, modifier = Modifier.widthIn(min = 22.dp))
                        Text(inlineMd(b.text, link, codeBg, onLink))
                    }
                    is MdHint -> {
                        val c = when (b.style) { "success" -> Color(0xFF4CAF50); "warning" -> Color(0xFFE8B84A); "danger" -> Color(0xFFE5484D); else -> Color(0xFF6FB6FF) }
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, c)) {
                            Text(inlineMd(b.text, link, codeBg, onLink), Modifier.padding(10.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    is MdCode -> Surface(color = codeBg, shape = RoundedCornerShape(8.dp)) {
                        Text(b.text, Modifier.padding(8.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                    MdRule -> HorizontalDivider()
                }
            }
        }
    }
}
