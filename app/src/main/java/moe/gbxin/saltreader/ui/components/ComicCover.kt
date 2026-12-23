package moe.gbxin.saltreader.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import moe.gbxin.saltreader.R
import moe.gbxin.saltreader.data.ComicBook
import moe.gbxin.saltreader.data.DerivedCoverRevision

/**
 * Process-wide cover cache: covers are derived cache files, so evicting them is always safe.
 * 容量随进程堆自适应：1/8 堆，最多 48MB；小屏设备不会因为固定 32MB 而频繁抖动，大堆设备也
 * 不会把封面长期霸占内存。
 */
private val COVER_CACHE_BYTES: Int = run {
    // 低内存设备（<=256MB 堆）更保守，避免封面把可用的页缓存/解码空间挤掉。
    val heap = Runtime.getRuntime().maxMemory()
    if (heap <= 256L * 1024L * 1024L) {
        (heap / 12).coerceAtMost(24L * 1024L * 1024L)
    } else {
        (heap / 8).coerceAtMost(48L * 1024L * 1024L)
    }.toInt()
}

/** Grid/list covers are small; bucketed to 240/480px so every view shares the same cached bitmap. */
private const val DEFAULT_TARGET_WIDTH_PX = 480

@OptIn(ExperimentalCoroutinesApi::class)
private val coverDecodeDispatcher = Dispatchers.IO.limitedParallelism(4)

private val coverCache = object : LruCache<String, Bitmap>(COVER_CACHE_BYTES) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
}.also {
    DerivedCoverRevision.onInvalidatePath = { path ->
        it.remove("$path|240")
        it.remove("$path|480")
    }
}

/** 单飞去重表：同一张封面并发请求共享一次磁盘解码，避免快速滑动时重复解码。 */
private val inFlightCovers = ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()

private fun coverWidthBucket(targetWidthPx: Int): Int = if (targetWidthPx <= 240) 240 else 480

/** 缓存 key 只依赖路径与分桶宽度（封面重写/删除时由仓库显式失效），主线程零 stat() 系统调用。 */
private fun coverCacheKey(file: File, targetWidthPx: Int): String =
    "${file.absolutePath}|${coverWidthBucket(targetWidthPx)}"

/**
 * Loads a cover through the process-wide [LruCache]. Cache hits are pure memory lookups with zero
 * main-thread filesystem I/O; misses decode on a bounded IO dispatcher with single-flight dedup.
 */
@Composable
fun rememberCoverBitmap(file: File, targetWidthPx: Int = DEFAULT_TARGET_WIDTH_PX): ImageBitmap? {
    val revision by DerivedCoverRevision.revision.collectAsStateWithLifecycle()
    val bucket = coverWidthBucket(targetWidthPx)
    val path = file.absolutePath
    val cached = remember(path, bucket, revision) { peekCoverBitmap(file, bucket) }
    val bitmap by produceState<ImageBitmap?>(initialValue = cached, path, bucket, revision) {
        value = cached ?: loadCoverBitmapSingleFlight(file, bucket)?.asImageBitmap()
    }
    return bitmap
}

/** 纯内存查表，主线程零 I/O。 */
private fun peekCoverBitmap(file: File, bucket: Int): ImageBitmap? =
    coverCache.get(coverCacheKey(file, bucket))?.asImageBitmap()

private suspend fun loadCoverBitmapSingleFlight(file: File, bucket: Int): Bitmap? {
    val key = coverCacheKey(file, bucket)
    coverCache.get(key)?.let { return it }
    val created = CompletableDeferred<Bitmap?>()
    val existing = inFlightCovers.putIfAbsent(key, created)
    if (existing != null) return existing.await()
    return try {
        val decoded = withContext(coverDecodeDispatcher) {
            runCatching { decodeCoverBitmap(file, bucket, key) }.getOrNull()
        }
        created.complete(decoded)
        decoded
    } catch (t: Throwable) {
        created.complete(null)
        throw t
    } finally {
        inFlightCovers.remove(key, created)
    }
}

private fun decodeCoverBitmap(file: File, bucket: Int, key: String): Bitmap? {
    coverCache.get(key)?.let { return it }
    if (!file.isFile) return null

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    val options = BitmapFactory.Options().apply {
        inSampleSize = sampleSizeFor(bounds.outWidth, bucket)
        // Covers are JPEGs without alpha; 565 halves the cache footprint with no visible loss.
        inPreferredConfig = Bitmap.Config.RGB_565
    }
    return BitmapFactory.decodeFile(file.absolutePath, options)?.also { coverCache.put(key, it) }
}

private fun sampleSizeFor(sourceWidth: Int, targetWidthPx: Int): Int {
    if (targetWidthPx <= 0) return 1
    var sample = 1
    while (sourceWidth / (sample * 2) >= targetWidthPx) sample *= 2
    return sample
}

@Composable
fun ComicCover(
    book: ComicBook,
    coverFile: File,
    modifier: Modifier = Modifier,
    radius: Int = 20,
    showTitleFallback: Boolean = true,
    /** 目标解码宽度（px）：调用方按实际显示尺寸传入，避免网格封面按 640px 解码浪费内存。 */
    targetWidthPx: Int = DEFAULT_TARGET_WIDTH_PX,
) {
    val bitmap = rememberCoverBitmap(coverFile, targetWidthPx)
    val shape = remember(radius) { RoundedCornerShape(radius.dp) }
    val accent = book.accent?.let { Color(it) } ?: MaterialTheme.colorScheme.primaryContainer
    val backdrop = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(modifier.clip(shape).background(backdrop)) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = stringResource(R.string.settings_cover_content_description, book.title),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            // Books without a real cover (e.g. an EPUB with no cover image) get a calm solid
            // placeholder in the book's accent colour; a gradient reads as a loading state.
            Box(
                Modifier.fillMaxSize().background(accent),
                contentAlignment = Alignment.Center,
            ) {
                if (showTitleFallback) {
                    // Contrast-aware fallback foreground: dynamic color primaries can be light in dark themes.
                    val onAccent = if (accent.luminance() > 0.5f) Color(0xFF1A1C1E) else Color(0xFFF7EEDF)
                    Text(
                        text = book.title.take(1),
                        color = onAccent,
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 56.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/**
 * 进程内存吃紧时裁剪封面缓存。封面是派生数据，随时可以重新解码；
 * 这里只裁到 1/4 容量而不是清空，避免用户切回书架时所有封面同时重解码造成卡顿。
 */
internal fun trimCoverCache() {
    coverCache.trimToSize(COVER_CACHE_BYTES / 4)
}
