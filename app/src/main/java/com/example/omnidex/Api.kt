package com.example.omnidex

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
    suspend fun cardsPage(params: List<Pair<String, String>>): JSONObject {
        val b = okhttp3.HttpUrl.Builder().scheme("https").host("api.gatcg.com").addPathSegments("cards/search")
        params.forEach { (k, v) -> b.addQueryParameter(k, v) }
        return JSONObject(call(Request.Builder().url(b.build()).build()))
    }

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
