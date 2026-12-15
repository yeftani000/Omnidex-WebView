package com.example.omnidex

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.activity.result.IntentSenderRequest
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// =============================================================== shimmer / skeleton
fun Modifier.shimmer(): Modifier = composed {
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(0f, 1200f, infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart), label = "x")
    val base = MaterialTheme.colorScheme.surfaceVariant
    val hi = MaterialTheme.colorScheme.secondaryContainer
    background(Brush.linearGradient(listOf(base, hi, base), start = Offset(x - 400f, 0f), end = Offset(x, 200f)))
}

// =============================================================== image cache (WebP)
/**
 * Card images are downloaded once, resized + re-encoded to lossy WebP (tens of KB) and cached on disk.
 * If Google Drive is connected, the WebP files are also uploaded to / restored from the user's Drive.
 *  - THUMB : max side 300 px, target <= 25 KB   (list rows)
 *  - DETAIL: max side 800 px, target <= 70 KB   (card detail)
 */
object ImageStore {
    enum class Kind(val suffix: String, val maxSide: Int, val targetBytes: Int, val folder: String) {
        THUMB("t", 300, 25_000, "cards-thumb"),
        DETAIL("d", 800, 70_000, "cards-detail")
    }

    private lateinit var dir: File
    private val http = OkHttpClient.Builder().callTimeout(40, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inflight = ConcurrentHashMap<String, Deferred<File?>>()
    private val gate = Semaphore(4)

    fun init(ctx: Context) { dir = File(ctx.filesDir, "imgcache").apply { mkdirs() } }

    fun originUrl(path: String) = if (path.startsWith("http")) path else "https://api.gatcg.com$path"

    private fun name(path: String, kind: Kind): String {
        val h = MessageDigest.getInstance("SHA-1").digest(path.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)
        return "${h}_${kind.suffix}.webp"
    }

    fun stats(): Pair<Int, Long> {
        val fs = dir.listFiles().orEmpty()
        return fs.size to fs.sumOf { it.length() }
    }

    fun clear() { dir.listFiles()?.forEach { it.delete() } }

    /** Local WebP file for [path] (downloads / converts / restores from Drive when needed). */
    suspend fun load(path: String, kind: Kind): File? {
        val n = name(path, kind)
        val f = File(dir, n)
        if (f.exists() && f.length() > 0) return f
        val job = inflight.getOrPut(n) { scope.async { try { produce(path, kind, n, f) } finally { inflight.remove(n) } } }
        return job.await()
    }

    private suspend fun produce(path: String, kind: Kind, n: String, f: File): File? = gate.withPermit {
        try {
            // 1) already on Google Drive?
            DriveSync.download(kind, n)?.let { f.writeBytes(it); return@withPermit f }
            // 2) original -> resized WebP
            val src = http.newCall(Request.Builder().url(originUrl(path)).build()).execute().use { r ->
                if (!r.isSuccessful) return@withPermit null
                r.body?.bytes() ?: return@withPermit null
            }
            val webp = encode(src, kind)
            f.writeBytes(webp)
            DriveSync.enqueueUpload(kind, n, webp)
            f
        } catch (e: Exception) { null }
    }

    @Suppress("DEPRECATION")
    private fun encode(src: ByteArray, kind: Kind): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(src, 0, src.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= kind.maxSide) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(src, 0, src.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IllegalStateException("decode failed")
        val fmt = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        var side = kind.maxSide
        var last = ByteArray(0)
        repeat(4) {
            val cur = bmp.scaleTo(side)
            for (q in intArrayOf(82, 72, 62, 52, 42, 32)) {
                val bos = ByteArrayOutputStream()
                cur.compress(fmt, q, bos)
                last = bos.toByteArray()
                if (last.size <= kind.targetBytes) return last
            }
            side = (side * 0.85).toInt()           // still too big at q32 -> shrink and retry
        }
        return last
    }

    private fun Bitmap.scaleTo(maxSide: Int): Bitmap {
        val s = maxSide.toFloat() / maxOf(width, height)
        return if (s >= 1f) this else Bitmap.createScaledBitmap(this, (width * s).toInt().coerceAtLeast(1), (height * s).toInt().coerceAtLeast(1), true)
    }
}

/** Card image: shimmer while loading, WebP from cache/Drive, falls back to the original URL if conversion fails. */
@Composable
fun CardImage(path: String?, kind: ImageStore.Kind, modifier: Modifier, contentScale: ContentScale = ContentScale.Crop) {
    val state by produceState<Pair<Boolean, File?>>(false to null, path, kind) {
        value = if (path.isNullOrBlank()) true to null else true to ImageStore.load(path, kind)
    }
    when {
        !state.first -> Box(modifier.shimmer())
        state.second != null -> AsyncImage(model = state.second, contentDescription = null, modifier = modifier, contentScale = contentScale)
        !path.isNullOrBlank() -> AsyncImage(model = ImageStore.originUrl(path), contentDescription = null, modifier = modifier, contentScale = contentScale)
        else -> Box(modifier.shimmer())
    }
}

// =============================================================== Google Drive sync (drive.file scope, plain REST)
/**
 * Stores the WebP files in the user's Google Drive: My Drive / OmnidexGA / cards-thumb + cards-detail.
 * Uses the Google Identity Authorization API (scope drive.file = only files this app created).
 * Requires an Android OAuth client (package + SHA-1) in Google Cloud — see README.
 */
object DriveSync {
    val connected = mutableStateOf(false)
    val status = mutableStateOf("Belum terhubung")

    private const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    private const val FILES = "https://www.googleapis.com/drive/v3/files"
    private val http = OkHttpClient.Builder().callTimeout(60, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val uploads = Semaphore(2)

    private var activity: Activity? = null
    private var launcher: ((IntentSenderRequest) -> Unit)? = null
    @Volatile private var token: String? = null
    private val folderIds = ConcurrentHashMap<ImageStore.Kind, String>()
    private val index = ConcurrentHashMap<String, String>()     // file name -> Drive file id
    @Volatile private var ready = false

    private fun prefs() = activity!!.getSharedPreferences("omnidex", 0)

    fun init(act: Activity, launch: (IntentSenderRequest) -> Unit) {
        activity = act; launcher = launch
        if (prefs().getBoolean("drive_enabled", false)) authorize(false)
    }

    /** @param interactive true = may show the Google consent screen. */
    fun authorize(interactive: Boolean) {
        val act = activity ?: return
        status.value = "Menghubungkan…"
        val req = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()
        Identity.getAuthorizationClient(act).authorize(req)
            .addOnSuccessListener { res ->
                if (res.hasResolution()) {
                    if (interactive) res.pendingIntent?.let { launcher?.invoke(IntentSenderRequest.Builder(it).build()) }
                    else status.value = "Perlu izin — buka pengaturan gambar dan tekan Hubungkan"
                } else onToken(res.accessToken)
            }
            .addOnFailureListener { e -> status.value = "Gagal: ${e.message}" }
    }

    fun onAuthResult(data: Intent?) {
        val act = activity ?: return
        try { onToken(Identity.getAuthorizationClient(act).getAuthorizationResultFromIntent(data).accessToken) }
        catch (e: Exception) { status.value = "Dibatalkan / gagal: ${e.message}" }
    }

    fun disconnect() {
        token = null; ready = false; connected.value = false; index.clear(); folderIds.clear()
        status.value = "Belum terhubung"
        prefs().edit().putBoolean("drive_enabled", false).apply()
    }

    private fun onToken(t: String?) {
        if (t == null) { status.value = "Tidak ada token"; return }
        token = t; connected.value = true
        prefs().edit().putBoolean("drive_enabled", true).apply()
        status.value = "Terhubung — menyiapkan folder…"
        scope.launch {
            try { prepare(); status.value = "Terhubung • ${index.size} gambar di Drive" }
            catch (e: Exception) { status.value = "Terhubung, tapi folder gagal: ${e.message}" }
        }
    }

    /** Re-authorize without UI (access tokens last ~1h). Blocks the calling IO thread up to 10 s. */
    private fun refreshBlocking(): String? {
        val act = activity ?: return null
        val latch = CountDownLatch(1)
        var fresh: String? = null
        val req = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()
        Identity.getAuthorizationClient(act).authorize(req)
            .addOnSuccessListener { res -> if (!res.hasResolution()) fresh = res.accessToken; latch.countDown() }
            .addOnFailureListener { latch.countDown() }
        latch.await(10, TimeUnit.SECONDS)
        if (fresh != null) token = fresh
        return fresh
    }

    private fun exec(mk: (String) -> Request): okhttp3.Response {
        var r = http.newCall(mk(token ?: throw IllegalStateException("no token"))).execute()
        if (r.code == 401) {
            r.close()
            val nt = refreshBlocking() ?: throw IllegalStateException("token expired")
            r = http.newCall(mk(nt)).execute()
        }
        return r
    }

    private fun jsonGet(url: okhttp3.HttpUrl): JSONObject =
        exec { Request.Builder().url(url).header("Authorization", "Bearer $it").build() }.use { r ->
            if (!r.isSuccessful) throw Exception("Drive ${r.code}")
            JSONObject(r.body!!.string())
        }

    private fun findFolder(name: String, parent: String?): String? {
        val q = "name='$name' and mimeType='application/vnd.google-apps.folder' and trashed=false" +
            (parent?.let { " and '$it' in parents" } ?: "")
        val url = FILES.toHttpUrl().newBuilder().addQueryParameter("q", q)
            .addQueryParameter("fields", "files(id,name)").addQueryParameter("pageSize", "10").build()
        return jsonGet(url).optJSONArray("files")?.optJSONObject(0)?.optString("id")
    }

    private fun createFolder(name: String, parent: String?): String {
        val meta = JSONObject().put("name", name).put("mimeType", "application/vnd.google-apps.folder")
        if (parent != null) meta.put("parents", JSONArray().put(parent))
        return exec {
            Request.Builder().url("$FILES?fields=id").header("Authorization", "Bearer $it")
                .post(meta.toString().toRequestBody("application/json; charset=UTF-8".toMediaType())).build()
        }.use { r ->
            if (!r.isSuccessful) throw Exception("Drive ${r.code}")
            JSONObject(r.body!!.string()).getString("id")
        }
    }

    private fun ensureFolder(name: String, parent: String?) = findFolder(name, parent) ?: createFolder(name, parent)

    private fun prepare() {
        val root = ensureFolder("OmnidexGA", null)
        for (k in ImageStore.Kind.values()) {
            val id = ensureFolder(k.folder, root)
            folderIds[k] = id
            var page: String? = null
            do {
                val b = FILES.toHttpUrl().newBuilder().addQueryParameter("q", "'$id' in parents and trashed=false")
                    .addQueryParameter("fields", "nextPageToken,files(id,name)").addQueryParameter("pageSize", "1000")
                page?.let { b.addQueryParameter("pageToken", it) }
                val j = jsonGet(b.build())
                j.optJSONArray("files")?.objs()?.forEach { index[it.getString("name")] = it.getString("id") }
                page = j.optString("nextPageToken").takeIf { it.isNotBlank() }
            } while (page != null)
        }
        ready = true
    }

    /** WebP bytes from Drive, or null (not connected / not there). */
    suspend fun download(kind: ImageStore.Kind, name: String): ByteArray? = withContext(Dispatchers.IO) {
        if (!ready) return@withContext null
        val id = index[name] ?: return@withContext null
        try {
            exec { Request.Builder().url("$FILES/$id?alt=media").header("Authorization", "Bearer $it").build() }.use { r ->
                if (r.isSuccessful) r.body?.bytes() else null
            }
        } catch (e: Exception) { null }
    }

    fun enqueueUpload(kind: ImageStore.Kind, name: String, bytes: ByteArray) {
        if (!ready || index.containsKey(name)) return
        val folder = folderIds[kind] ?: return
        scope.launch {
            uploads.withPermit {
                try {
                    val meta = JSONObject().put("name", name).put("parents", JSONArray().put(folder)).put("mimeType", "image/webp")
                    val body = MultipartBody.Builder().setType("multipart/related".toMediaType())
                        .addPart(meta.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
                        .addPart(bytes.toRequestBody("image/webp".toMediaType())).build()
                    exec {
                        Request.Builder().url("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id")
                            .header("Authorization", "Bearer $it").post(body).build()
                    }.use { r ->
                        if (r.isSuccessful) {
                            index[name] = JSONObject(r.body!!.string()).getString("id")
                            status.value = "Terhubung • ${index.size} gambar di Drive"
                        }
                    }
                } catch (_: Exception) { /* retried next time the image is requested */ }
            }
        }
    }
}
