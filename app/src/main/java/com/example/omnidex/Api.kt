package com.example.omnidex

import android.util.LruCache
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

object Api {
    private const val BASE = "https://api.gatcg.com/omnidex"
    private val client = OkHttpClient()

    private suspend fun call(req: Request): String = withContext(Dispatchers.IO) {
        client.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful && r.code != 200) {
                val msg = runCatching { JSONObject(body).getString("error") }.getOrDefault("HTTP ${r.code}")
                throw Exception(msg)
            }
            body
        }
    }

    suspend fun obj(path: String) = JSONObject(call(Request.Builder().url("$BASE$path").build()))
    suspend fun arr(path: String) = JSONArray(call(Request.Builder().url("$BASE$path").build()))

    /** GET /champions/?cards=all -> [{name, cards:[{uuid,name,slug,is_default}]}] */
    suspend fun championLineages(): List<JSONObject> =
        JSONArray(call(Request.Builder().url("https://api.gatcg.com/champions/?cards=all").build())).objs()

    /** GET /cards/search?<query> -> data[] */
    suspend fun cardsSearch(query: String): List<JSONObject> =
        (JSONObject(call(Request.Builder().url("https://api.gatcg.com/cards/search?$query").build())).optJSONArray("data") ?: JSONArray()).objs()

    /** GET /featured-sets?limit=999 -> [{name, uuid, image, sets:[{name,prefix,release_date,...}]}] */
    suspend fun featuredSets(): List<JSONObject> =
        JSONArray(call(Request.Builder().url("https://api.gatcg.com/featured-sets?limit=999").build())).objs()

    /** GET /option/search -> {type:[{text,value}], element:[...], class:[...], rarity:[{display,text,value}], ...} */
    suspend fun cardOptions(): JSONObject =
        JSONObject(call(Request.Builder().url("https://api.gatcg.com/option/search").build()))

    /** GET /cards/search with repeatable params. Returns the full envelope (data, has_more, total_cards, ...). */
    suspend fun cardsPage(params: List<Pair<String, String>>, maxAgeMs: Long = 6 * 3600_000L): JSONObject {
        val b = okhttp3.HttpUrl.Builder().scheme("https").host("api.gatcg.com").addPathSegments("cards/search")
        params.forEach { (k, v) -> b.addQueryParameter(k, v) }
        val url = b.build()
        val key = MessageDigest.getInstance("SHA-1").digest(url.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        val now = System.currentTimeMillis()
        // 1) memory, 2) disk (fresh), 3) network, 4) stale disk copy when offline
        mem.get(key)?.let { if (now - it.first < maxAgeMs) return JSONObject(it.second) }
        val f = cacheDir?.let { File(it, "$key.json") }
        if (f != null && f.exists() && now - f.lastModified() < maxAgeMs) {
            val t = withContext(Dispatchers.IO) { f.readText() }
            mem.put(key, now to t)
            return JSONObject(t)
        }
        val body = try { call(Request.Builder().url(url).build()) } catch (e: Exception) {
            if (f != null && f.exists()) return JSONObject(withContext(Dispatchers.IO) { f.readText() })
            throw e
        }
        mem.put(key, now to body)
        if (f != null) withContext(Dispatchers.IO) {
            runCatching {
                f.writeText(body)
                val all = f.parentFile?.listFiles()
                if (all != null && all.size > 300) all.sortedBy { it.lastModified() }.take(100).forEach { it.delete() }
            }
        }
        return JSONObject(body)
    }

    /** Set from MainActivity: where API responses are cached on disk. */
    var cacheDir: File? = null
    private val mem = LruCache<String, Pair<Long, String>>(80)

    /** GET /cards/{slug} (full card incl. level + life). */
    suspend fun cardBySlug(slug: String): JSONObject =
        JSONObject(call(Request.Builder().url("https://api.gatcg.com/cards/$slug").build()))

    suspend fun validate(raw: String, format: String): JSONObject {
        val json = JSONObject().put("raw", raw).put("format", format).toString()
        val req = Request.Builder().url("$BASE/decklist-validator")
            .post(json.toRequestBody("application/json".toMediaType())).build()
        return JSONObject(call(req))
    }
}

fun JSONArray.objs(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
