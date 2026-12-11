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

    /** Public Grand Archive card API (api.gatcg.com/cards/search). Used to look up champion Life by name. */
    suspend fun cardSearch(name: String): List<JSONObject> = withContext(Dispatchers.IO) {
        val url = okhttp3.HttpUrl.Builder().scheme("https").host("api.gatcg.com").addPathSegments("cards/search")
            .addQueryParameter("name", name).build()
        client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw Exception("HTTP ${r.code}")
            val body = r.body?.string().orEmpty()
            val root = body.trim()
            val arr = if (root.startsWith("[")) JSONArray(root) else JSONObject(root).optJSONArray("data") ?: JSONArray()
            arr.objs()
        }
    }

    suspend fun validate(raw: String, format: String): JSONObject {
        val json = JSONObject().put("raw", raw).put("format", format).toString()
        val req = Request.Builder().url("$BASE/decklist-validator")
            .post(json.toRequestBody("application/json".toMediaType())).build()
        return JSONObject(call(req))
    }
}

fun JSONArray.objs(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
