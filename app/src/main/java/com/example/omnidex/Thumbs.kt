package com.example.omnidex

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.LruCache
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

/**
 * Persistent thumbnail cache. Every card image is downloaded once, down-scaled to ~THUMB_W px wide and
 * stored as a small WebP file in app storage (filesDir/thumbs). Later loads come from disk (no network).
 */
object ThumbCache {
    private const val THUMB_W = 200          // px, target width of the cached thumbnail
    private const val QUALITY = 70           // WebP quality
    private const val MAX_BYTES = 40L * 1024 * 1024
    private var dir: File? = null
    private val client = OkHttpClient()
    private val gate = Semaphore(4)          // at most 4 concurrent downloads
    private var writes = 0
    private val mem = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun init(ctx: Context) { if (dir == null) dir = File(ctx.filesDir, "thumbs").apply { mkdirs() } }

    fun peek(url: String, w: Int = THUMB_W): Bitmap? = mem.get("$url@$w")

    private fun key(url: String, w: Int) =
        MessageDigest.getInstance("SHA-1").digest("$url@$w".toByteArray()).joinToString("") { "%02x".format(it) } + ".webp"

    @Suppress("DEPRECATION")
    private fun webp(): Bitmap.CompressFormat =
        if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP

    suspend fun get(url: String, w: Int = THUMB_W): Bitmap? = withContext(Dispatchers.IO) {
        val mk = "$url@$w"
        mem.get(mk)?.let { return@withContext it }
        val d = dir ?: return@withContext null
        val f = File(d, key(url, w))
        if (f.exists()) {
            BitmapFactory.decodeFile(f.path)?.let { f.setLastModified(System.currentTimeMillis()); mem.put(mk, it); return@withContext it }
            f.delete()
        }
        try {
            val bytes = gate.withPermit {
                client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (!r.isSuccessful) return@withPermit null
                    r.body?.bytes()
                }
            } ?: return@withContext null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= w) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return@withContext null
            val bmp = if (decoded.width > w)
                Bitmap.createScaledBitmap(decoded, w, (decoded.height * w.toFloat() / decoded.width).toInt().coerceAtLeast(1), true)
                    .also { if (it !== decoded) decoded.recycle() }
            else decoded

            val tmp = File(d, f.name + ".tmp")
            tmp.outputStream().use { bmp.compress(webp(), QUALITY, it) }
            tmp.renameTo(f)
            mem.put(mk, bmp)
            if (++writes % 40 == 0) prune()
            bmp
        } catch (e: Exception) { null }
    }

    private fun prune() {
        val files = dir?.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) { if (total <= MAX_BYTES) break; total -= f.length(); f.delete() }
    }

    fun sizeBytes(): Long = dir?.listFiles()?.sumOf { it.length() } ?: 0L
    fun count(): Int = dir?.listFiles()?.size ?: 0
    fun clear() { mem.evictAll(); dir?.listFiles()?.forEach { it.delete() } }
}

// ------------------------------------------------------------------ skeleton / shimmer
@Composable
fun shimmerBrush(): Brush {
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(
        initialValue = -300f, targetValue = 900f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart), label = "x"
    )
    val base = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val hi = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.20f)
    return Brush.linearGradient(listOf(base, hi, base), start = Offset(x, 0f), end = Offset(x + 300f, 120f))
}

@Composable
fun SkeletonBox(modifier: Modifier, radius: Dp = 6.dp) {
    Box(modifier.clip(RoundedCornerShape(radius)).background(shimmerBrush()))
}

@Composable
fun CardRowSkeleton() {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SkeletonBox(Modifier.width(64.dp).height(90.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SkeletonBox(Modifier.fillMaxWidth(0.55f).height(16.dp), 4.dp)
            SkeletonBox(Modifier.fillMaxWidth(0.8f).height(12.dp), 4.dp)
            SkeletonBox(Modifier.fillMaxWidth(0.4f).height(12.dp), 4.dp)
            SkeletonBox(Modifier.fillMaxWidth(0.95f).height(12.dp), 4.dp)
        }
    }
}

/** Thumbnail from the local WebP cache (downloads + converts on first use). */
@Composable
fun CachedThumb(url: String?, modifier: Modifier) {
    val state by produceState(initialValue = url?.let { ThumbCache.peek(it) } to (url == null), url) {
        value = if (url == null) null to true else ThumbCache.get(url) to true
    }
    val (bmp, done) = state
    when {
        bmp != null -> Image(bmp.asImageBitmap(), null, modifier.clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
        done -> Box(modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
            Text("?", style = MaterialTheme.typography.titleMedium)
        }
        else -> SkeletonBox(modifier)
    }
}

/** Card art as a dimmed, top-aligned backdrop (uses the same local WebP cache, a bit larger than list thumbnails). */
@Composable
fun CachedBackdrop(url: String?, modifier: Modifier, alpha: Float = 0.85f) {
    val bmp by produceState(initialValue = url?.let { ThumbCache.peek(it, 720) }, url) {
        value = if (url == null) null else ThumbCache.get(url, 720)
    }
    bmp?.let { Image(it.asImageBitmap(), null, modifier.graphicsLayer { scaleX = 1.35f; scaleY = 1.35f }, contentScale = ContentScale.Crop, alignment = androidx.compose.ui.BiasAlignment(0f, -0.83f), alpha = alpha) }
}
