package moe.gbxin.saltreader.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.os.ParcelFileDescriptor
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import androidx.core.net.toUri
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 页面源接口（契约）：
 * - [pageCount] 取索引阶段算好的 `book.pageCount`，source 不做页面枚举 I/O；
 * - [prepare] 首次打开前调用（IO 线程）：可枚举真实页数/建立映射，默认返回 [pageCount]；
 * - [loadPage] 可能做阻塞 I/O，内部统一切到 Dispatchers.IO；
 * - [close] 释放文件句柄/渲染器。
 */
/**
 * 可按区域解码的一页（超长条漫分块渲染用）。
 *
 * 解码器只持有该页的压缩字节，按需解出可见区域，避免一张 800×20000 的页面整块解码成
 * 几十 MB 的位图；调用方负责串行访问并在不再需要时 [close]。
 */
class RegionPage internal constructor(
    val width: Int,
    val height: Int,
    private val decoder: BitmapRegionDecoder,
) : Closeable {
    fun decodeRegion(rect: Rect, sample: Int): Bitmap? = runCatching {
        decoder.decodeRegion(
            rect,
            BitmapFactory.Options().apply {
                inSampleSize = sample.coerceAtLeast(1)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        )
    }.getOrNull()

    override fun close() {
        runCatching { decoder.recycle() }
    }
}

interface ComicPageSource : Closeable {
    val pageCount: Int

    suspend fun prepare(): Int = pageCount

    suspend fun loadPage(index: Int, targetWidth: Int): Bitmap?

    /** 页的像素尺寸（只读图片头，不整页解码）；不支持分块渲染的源返回 null。 */
    suspend fun pageSize(index: Int): Size? = null

    /** 打开按区域解码的页；源不支持时返回 null（调用方回退到整页解码）。 */
    suspend fun openRegionPage(index: Int): RegionPage? = null
}

/** 内部阻塞式读取接口：同一文件内的页面源互相复用真正干活的实现，避免二次调度。 */
private interface BlockingPageSource {
    fun loadBlocking(index: Int, targetWidth: Int): Bitmap?
    fun pageSizeBlocking(index: Int): Size? = null
    fun openRegionPageBlocking(index: Int): RegionPage? = null
}

/** 所有页面源的公共基类：惰性打开逻辑在子类中，loadPage 统一在 IO 线程执行。 */
private abstract class LazyPageSource(override val pageCount: Int) : ComicPageSource, BlockingPageSource {
    final override suspend fun loadPage(index: Int, targetWidth: Int): Bitmap? =
        withContext(Dispatchers.IO) { loadBlocking(index, targetWidth) }

    final override suspend fun pageSize(index: Int): Size? =
        withContext(Dispatchers.IO) { pageSizeBlocking(index) }

    final override suspend fun openRegionPage(index: Int): RegionPage? =
        withContext(Dispatchers.IO) { openRegionPageBlocking(index) }
}

/** 一页的原始字节（可能来自合并读取的大缓冲区，用区间表示）。 */
private class PageBytes(val bytes: ByteArray, val offset: Int, val length: Int)

private fun pageBytesSize(page: PageBytes): Size? = runCatching {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(page.bytes, page.offset, page.length, options)
    if (options.outWidth > 0 && options.outHeight > 0) Size(options.outWidth, options.outHeight) else null
}.getOrNull()

// ByteArray 重载在 API 31 起标记为 deprecated，但 ByteBuffer 版本只有 31+ 才有；
// minSdk 26 下必须继续用它。
@Suppress("DEPRECATION")
private fun pageBytesOpenRegion(page: PageBytes): RegionPage? {
    val size = pageBytesSize(page) ?: return null
    val decoder = runCatching {
        BitmapRegionDecoder.newInstance(page.bytes, page.offset, page.length, false)
    }.getOrNull() ?: return null
    return RegionPage(size.width, size.height, decoder)
}

/** 书元数据无效（或文字型书没有页图）时返回空源，保证 pageSource() 不抛异常。 */
private class EmptyPageSource(override val pageCount: Int) : ComicPageSource {
    override suspend fun loadPage(index: Int, targetWidth: Int): Bitmap? = null
    override fun close() = Unit
}

/**
 * 打开书籍文档：优先用索引阶段记录的 document URI（省一次逐级 SAF 目录枚举），
 * 记录缺失或已失效时回退到按路径重新解析。
 */
internal fun openBookDocument(context: Context, book: ComicBook): RemoteZipReader? {
    book.documentUri?.let { raw ->
        val uri = runCatching { raw.toUri() }.getOrNull()
        if (uri != null) RemoteZipReader.open(context, uri)?.let { return it }
    }
    val uri = resolveDocumentUri(context, book.treeUri, book.documentPath) ?: return null
    return RemoteZipReader.open(context, uri)
}

/** 页面源工厂：同步构造、零 I/O；具体打开动作推迟到第一次 prepare/loadPage。 */
internal object ComicPageSourceFactory {
    fun open(book: ComicBook, context: Context): ComicPageSource {
        if (book.pageCount <= 0) return EmptyPageSource(book.pageCount)
        return when (book.kind) {
            BookKind.FOLDER -> SafFolderPageSource(book, context)
            BookKind.PDF -> SafPdfPageSource(book, context)
            // 文字型书由原生文字阅读器渲染章节，不经过页面源。
            BookKind.TEXT -> EmptyPageSource(book.pageCount)
            BookKind.ARCHIVE ->
                if (isEpubArchive(book)) EpubImagePageSource(book, context)
                else RemoteZipArchivePageSource(book, context)
        }
    }
}

/**
 * 普通 ZIP/CBZ：用 [RemoteZipReader] 直接从 SAF 文档随机读图片条目。
 * 不再把整包复制到应用缓存；prepare() 惰性枚举中央目录并返回真实页数。
 */
private class RemoteZipArchivePageSource(
    private val book: ComicBook,
    private val context: Context,
) : LazyPageSource(book.pageCount) {
    private val lock = Any()
    private val ioLock = Any()
    private var reader: RemoteZipReader? = null

    // 直接缓存 Entry（而不是名字）：loadBlocking 用 readEntry(entry) 重载，避免每页 O(条目数) 查找。
    private var pages: List<RemoteZipReader.Entry>? = null
    @Volatile
    private var closed = false

    /** 条漫分块渲染会先查尺寸再按区域解码，缓存最近一页的字节避免重复读取。 */
    @Volatile
    private var lastPageBytes: Pair<Int, PageBytes>? = null

    override suspend fun prepare(): Int = withContext(Dispatchers.IO) {
        ensureParsed()?.size ?: pageCount
    }

    private fun ensureParsed(): List<RemoteZipReader.Entry>? {
        synchronized(lock) {
            if (closed) return null
            pages?.let { return it }
        }
        return synchronized(ioLock) {
            synchronized(lock) {
                if (closed) return@synchronized null
                pages?.let { return@synchronized it }
            }
            val opened = openBookDocument(context, book) ?: return@synchronized null
            val list = runCatching { opened.imageEntries() }.getOrNull().orEmpty()
            if (list.isEmpty()) {
                opened.close()
                return@synchronized null
            }
            synchronized(lock) {
                if (closed) {
                    runCatching { opened.close() }
                    return@synchronized null
                }
                reader = opened
                pages = list
                list
            }
        }
    }

    private fun readPageBytes(index: Int, cacheForRegion: Boolean = false): PageBytes? {
        lastPageBytes?.let { (cachedIndex, cached) -> if (cachedIndex == index) return cached }
        val list = ensureParsed() ?: return null
        val opened = synchronized(lock) { reader } ?: return null
        val entry = list.getOrNull(index) ?: return null
        val view = runCatching { opened.readEntryView(entry, PageIndexing.MAX_PAGE_BYTES) }.getOrNull() ?: return null
        val page = PageBytes(view.bytes, view.offset, view.length)
        lastPageBytes = if (cacheForRegion) index to page else null
        return page
    }

    override fun loadBlocking(index: Int, targetWidth: Int): Bitmap? {
        val page = readPageBytes(index, cacheForRegion = false) ?: return null
        return decodePage(page.bytes, targetWidth, page.offset, page.length)
    }

    override fun pageSizeBlocking(index: Int): Size? {
        val list = ensureParsed() ?: return null
        val opened = reader ?: return null
        val entry = list.getOrNull(index) ?: return null
        // 优先仅解压前 64KB 探头读图片尺寸，失败再回退整页。
        val prefix = runCatching { opened.readEntryPrefix(entry, 64 * 1024) }.getOrNull()
        if (prefix != null) {
            pageBytesSize(PageBytes(prefix, 0, prefix.size))?.let { return it }
        }
        return readPageBytes(index, cacheForRegion = false)?.let(::pageBytesSize)
    }

    override fun openRegionPageBlocking(index: Int): RegionPage? =
        readPageBytes(index, cacheForRegion = true)?.let(::pageBytesOpenRegion)

    override fun close() {
        synchronized(lock) {
            closed = true
            lastPageBytes = null
            runCatching { reader?.close() }
            reader = null
            pages = null
        }
    }
}

/**
 * 图片型 EPUB 的 spine→图片条目映射缓存（页序即 spine 顺序）。
 *
 * 解析它需要逐个读取 spine 里的 XHTML（151 页的书约 38ms + 数百次 ZIP 读），
 * 但结果只取决于文件内容；按 id + 指纹落盘后，重新打开书不必再扫一遍。
 */
@Serializable
private data class EpubPageMap(val pages: List<String?>)

private val epubMapJson = Json { ignoreUnknownKeys = true; encodeDefaults = false }

/** 与 LibraryRepository 的 textCacheDir 保持一致：清缓存 / 删除书时按 `<id>_` 前缀一并清理。 */
internal fun epubPageMapCacheFile(
    context: Context,
    bookId: String,
    modifiedAt: Long,
    sizeBytes: Long,
): File = File(File(context.cacheDir, "text"), "${bookId}_${modifiedAt}_${sizeBytes}.epubmap.json")

/** 供索引阶段复用：分类已经算出映射，顺手落盘，这样连首次打开也不用再扫一遍 spine。 */
internal fun writeEpubPageMapCache(
    context: Context,
    bookId: String,
    modifiedAt: Long,
    sizeBytes: Long,
    names: List<String>,
) {
    val file = epubPageMapCacheFile(context, bookId, modifiedAt, sizeBytes)
    runCatching {
        file.parentFile?.mkdirs()
        val payload = epubMapJson.encodeToString(EpubPageMap(names)).toByteArray(Charsets.UTF_8)
        // 派生缓存：不需要 fsync。
        writeFileAtomically(file, sync = false) { out -> out.write(payload) }
    }
}

/**
 * 图片型 EPUB：同样用 RemoteZipReader 直读自身 ZIP，但页序/页数来自 spine→图片条目映射
 * （不是 ZIP 里的全部图片）。[prepare] 惰性解析映射并返回真实页数。
 */
private class EpubImagePageSource(
    private val book: ComicBook,
    private val context: Context,
) : LazyPageSource(book.pageCount) {
    private val lock = Any()
    private val ioLock = Any()
    private var reader: RemoteZipReader? = null

    // spine 页序的 Entry 列表：名字列表只映射一次，loadBlocking 不再每页按名字查找。
    // 极少数 EPUB 的 spine 指向 central directory 里不存在的条目：这里保留 null 占位，
    // 保证页数（page/prepare 的映射）与 spine 一致，缺页只是该页加载返回 null，
    // 而不是把后续页整体前移、打乱页码。
    private var pages: List<RemoteZipReader.Entry?>? = null
    @Volatile
    private var closed = false
    @Volatile
    private var lastPageBytes: Pair<Int, PageBytes>? = null

    override suspend fun prepare(): Int = withContext(Dispatchers.IO) {
        ensureParsed()?.size ?: pageCount
    }

    private fun ensureParsed(): List<RemoteZipReader.Entry?>? {
        synchronized(lock) {
            if (closed) return null
            pages?.let { return it }
        }
        return synchronized(ioLock) {
            synchronized(lock) {
                if (closed) return@synchronized null
                pages?.let { return@synchronized it }
            }
            val opened = openBookDocument(context, book) ?: return@synchronized null
            val cacheFile = epubPageMapCacheFile(context, book.id, book.modifiedAt, book.sizeBytes)

            fun mapNames(names: List<String?>): List<RemoteZipReader.Entry?> =
                names.map { name -> if (name.isNullOrEmpty()) null else opened.entry(name) }

            // 命中缓存：省掉逐页读取 spine XHTML 的分类扫描（书越大省得越多）。
            var list = readEpubPageMap(cacheFile)?.let(::mapNames)
            if (list.isNullOrEmpty() || list.all { it == null }) {
                // 缓存不存在或已失效（条目全解析不出来）：重新解析并写回。
                val mapping = runCatching { EpubIndexer.imagePageEntries(opened) }.getOrNull().orEmpty()
                if (mapping.isEmpty()) {
                    opened.close()
                    return@synchronized null
                }
                writeEpubPageMapCache(context, book.id, book.modifiedAt, book.sizeBytes, mapping)
                list = mapNames(mapping)
            }
            if (list.isEmpty() || list.all { it == null }) {
                opened.close()
                return@synchronized null
            }
            synchronized(lock) {
                if (closed) {
                    runCatching { opened.close() }
                    return@synchronized null
                }
                reader = opened
                pages = list
                list
            }
        }
    }

    private fun readEpubPageMap(file: File): List<String?>? = runCatching {
        if (!file.exists() || file.length() == 0L) null
        else epubMapJson.decodeFromString<EpubPageMap>(file.readText(Charsets.UTF_8)).pages
    }.getOrNull()

    private fun readPageBytes(index: Int, cacheForRegion: Boolean = false): PageBytes? {
        lastPageBytes?.let { (cachedIndex, cached) -> if (cachedIndex == index) return cached }
        val mapping = ensureParsed() ?: return null
        val opened = synchronized(lock) { reader } ?: return null
        val entry = mapping.getOrNull(index) ?: return null
        val view = runCatching { opened.readEntryView(entry, PageIndexing.MAX_PAGE_BYTES) }.getOrNull() ?: return null
        val page = PageBytes(view.bytes, view.offset, view.length)
        lastPageBytes = if (cacheForRegion) index to page else null
        return page
    }

    override fun loadBlocking(index: Int, targetWidth: Int): Bitmap? {
        val page = readPageBytes(index, cacheForRegion = false) ?: return null
        return decodePage(page.bytes, targetWidth, page.offset, page.length)
    }

    override fun pageSizeBlocking(index: Int): Size? {
        val mapping = ensureParsed() ?: return null
        val opened = reader ?: return null
        val entry = mapping.getOrNull(index) ?: return null
        val prefix = runCatching { opened.readEntryPrefix(entry, 64 * 1024) }.getOrNull()
        if (prefix != null) {
            pageBytesSize(PageBytes(prefix, 0, prefix.size))?.let { return it }
        }
        return readPageBytes(index, cacheForRegion = false)?.let(::pageBytesSize)
    }

    override fun openRegionPageBlocking(index: Int): RegionPage? =
        readPageBytes(index, cacheForRegion = true)?.let(::pageBytesOpenRegion)

    override fun close() {
        synchronized(lock) {
            closed = true
            lastPageBytes = null
            runCatching { reader?.close() }
            reader = null
            pages = null
        }
    }
}

/** SAF 图片文件夹：惰性列举直接子级图片（自然序），按 index 打开输入流。 */
private class SafFolderPageSource(
    private val book: ComicBook,
    private val context: Context,
) : LazyPageSource(book.pageCount) {
    private val lock = Any()
    private val ioLock = Any()
    private var pages: List<Uri>? = null
    @Volatile
    private var closed = false
    @Volatile
    private var lastPageBytes: Pair<Int, PageBytes>? = null

    private fun ensurePages(): List<Uri>? {
        synchronized(lock) {
            if (closed) return null
            pages?.let { return it }
        }
        return synchronized(ioLock) {
            synchronized(lock) {
                if (closed) return@synchronized null
                pages?.let { return@synchronized it }
            }
            val tree = runCatching { SafTree(context, book.treeUri.toUri()) }.getOrNull() ?: return@synchronized null
            // 优先直接用索引阶段保存的 documentUri 查子文件，省去逐层 SAF Binder IPC。
            val directDocId = book.documentUri?.let { raw ->
                runCatching { DocumentsContract.getDocumentId(raw.toUri()) }.getOrNull()
            }
            val children = directDocId?.let { tree.children(it, book.documentPath) }
                ?: run {
                    val folder = tree.find(book.documentPath) ?: return@synchronized null
                    if (!folder.isDirectory) return@synchronized null
                    tree.children(folder.documentId, folder.documentPath)
                }
                ?: return@synchronized null
            val list = children
                .filter { !it.isDirectory && PageIndexing.isComicImageName(it.name) }
                .sortedWith(compareBy(PageNameComparator) { it.name })
                .map { it.uri }
            synchronized(lock) {
                if (closed) return@synchronized null
                pages = list
                list
            }
        }
    }

    override fun loadBlocking(index: Int, targetWidth: Int): Bitmap? {
        val page = readPageBytes(index, cacheForRegion = false) ?: return null
        return decodePage(page.bytes, targetWidth, page.offset, page.length)
    }

    private fun readPageBytes(index: Int, cacheForRegion: Boolean = false): PageBytes? {
        lastPageBytes?.let { (cachedIndex, cached) -> if (cachedIndex == index) return cached }
        val list = ensurePages() ?: return null
        val uri = list.getOrNull(index) ?: return null
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { readBounded(it) }
        }.getOrNull() ?: return null
        val page = PageBytes(bytes, 0, bytes.size)
        lastPageBytes = if (cacheForRegion) index to page else null
        return page
    }

    override fun pageSizeBlocking(index: Int): Size? {
        val list = ensurePages() ?: return null
        val uri = list.getOrNull(index) ?: return null
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(input, null, options)
                if (options.outWidth > 0 && options.outHeight > 0) Size(options.outWidth, options.outHeight) else null
            }
        }.getOrNull()
    }

    override fun openRegionPageBlocking(index: Int): RegionPage? =
        readPageBytes(index, cacheForRegion = true)?.let(::pageBytesOpenRegion)

    override fun close() {
        synchronized(lock) {
            closed = true
            lastPageBytes = null
            pages = null
        }
    }
}

/** SAF PDF：惰性 openFileDescriptor → PdfRenderer，关闭时释放 fd。 */
private class SafPdfPageSource(
    private val book: ComicBook,
    private val context: Context,
) : LazyPageSource(book.pageCount) {
    /** 状态锁：只保护 closed / activeRenders / 句柄字段，不持有任何阻塞渲染。 */
    private val stateLock = Any()
    /** 渲染锁：PdfRenderer 同一时刻只允许一个打开的 Page，仅在 IO 线程获取。 */
    private val renderLock = Any()
    private var renderer: PdfRenderer? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var closed = false
    private var activeRenders = 0

    private fun ensureOpenLocked(): PdfRenderer? {
        synchronized(stateLock) {
            if (closed) return null
            renderer?.let { return it }
        }
        val fd = withBookDocumentUri(context, book) { uri ->
            runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        } ?: return null
        val pdf = try {
            PdfRenderer(fd)
        } catch (t: Exception) {
            runCatching { fd.close() }
            return null
        }
        val rejected = synchronized(stateLock) {
            if (closed) {
                true
            } else {
                descriptor = fd
                renderer = pdf
                false
            }
        }
        if (rejected) {
            runCatching { pdf.close() }
            runCatching { fd.close() }
            return null
        }
        return pdf
    }

    override fun loadBlocking(index: Int, targetWidth: Int): Bitmap? {
        synchronized(stateLock) {
            if (closed) return null
            activeRenders++
        }
        return try {
            synchronized(renderLock) {
                val pdf = ensureOpenLocked() ?: return null
                renderPdfPage(pdf, index, targetWidth)
            }
        } finally {
            var toCloseRenderer: PdfRenderer? = null
            var toCloseFd: ParcelFileDescriptor? = null
            synchronized(stateLock) {
                activeRenders--
                if (closed && activeRenders == 0) {
                    toCloseRenderer = renderer
                    toCloseFd = descriptor
                    renderer = null
                    descriptor = null
                }
            }
            runCatching { toCloseRenderer?.close() }
            runCatching { toCloseFd?.close() }
        }
    }

    override fun close() {
        var toCloseRenderer: PdfRenderer? = null
        var toCloseFd: ParcelFileDescriptor? = null
        synchronized(stateLock) {
            closed = true
            if (activeRenders == 0) {
                toCloseRenderer = renderer
                toCloseFd = descriptor
                renderer = null
                descriptor = null
            }
        }
        // 正在渲染时由最后一个 IO 线程负责释放，主线程 close() 绝不阻塞在渲染锁上。
        runCatching { toCloseRenderer?.close() }
        runCatching { toCloseFd?.close() }
    }
}

// ---------------------------------------------------------------------------
// 共享工具
// ---------------------------------------------------------------------------

/** 图片型 EPUB：kind 仍是 ARCHIVE，但文档扩展名是 epub，页序由 spine 决定。 */
internal fun isEpubArchive(book: ComicBook): Boolean =
    book.kind == BookKind.ARCHIVE && book.extension == "epub"

/** 有上限的流式读取；超过 [maxBytes] 返回 null（视为损坏/超限文件）。 */
internal fun readBounded(
    input: InputStream,
    maxBytes: Long = PageIndexing.MAX_PAGE_BYTES,
): ByteArray? {
    val output = ByteArrayOutputStream(64 * 1024)
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) return null
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}

internal fun isJpeg(bytes: ByteArray, offset: Int = 0): Boolean =
    bytes.size - offset > 2 && bytes[offset] == 0xFF.toByte() && bytes[offset + 1] == 0xD8.toByte()

/** 单页解码后位图预算：约 12MB（ARGB_8888 按每像素 4 字节算），避免超长条漫解成 64MB 单张位图。 */
/**
 * 单页位图的字节预算（ARGB_8888，约 16MB / 4MP）。这个值要同时满足两件事：
 * - 普通 1600×2400 的漫画页仍按原分辨率解码（15.4MB），不能为了省内存牺牲清晰度；
 * - 800×20000 这种超长条漫必须降到 1/4 像素，避免单张 64MB 直接 OOM。
 */
private const val MAX_DECODE_BYTES = 16L * 1024L * 1024L

/** 单页解码长边上限：超长条漫必须降采样到该范围内，避免超大纹理拖慢绘制。 */
private const val MAX_DECODE_SIDE = 8192

/**
 * 采样计算：在"尽量不小于 [targetWidth]"的前提下，同时满足
 * 总字节上限（ARGB_8888 按每像素 4 字节）与长边上限。
 *
 * 纯逻辑、不碰 Android API，方便 JVM 单测覆盖。
 */
internal object PageImageSampling {
    fun sampleSize(
        width: Int,
        height: Int,
        targetWidth: Int,
        maxBytes: Long = MAX_DECODE_BYTES,
        maxSide: Int = MAX_DECODE_SIDE,
    ): Int {
        if (width <= 0 || height <= 0) return 1
        val safeTarget = targetWidth.coerceIn(240, 4096)
        var sample = 1
        // 先按目标宽度降采样：最终宽度允许略大于目标，但不小于目标（与旧行为一致）。
        while (sample < MAX_SAMPLE) {
            val next = sample * 2
            if (width / next < safeTarget) break
            sample = next
        }
        // 再同时约束总字节与长边：超长条漫靠这一步才不会被解成整块大位图。
        val maxPixels = (maxBytes / 4L).coerceAtLeast(1L)
        while (sample < MAX_SAMPLE) {
            val sampledWidth = ceilDiv(width, sample)
            val sampledHeight = ceilDiv(height, sample)
            val pixels = sampledWidth * sampledHeight
            val longSide = maxOf(sampledWidth, sampledHeight)
            if (pixels <= maxPixels && longSide <= maxSide) break
            sample *= 2
        }
        return sample
    }

    /** 实际解码尺寸是向上取整，用 ceil 估算位图大小才准确。 */
    private fun ceilDiv(value: Int, divisor: Int): Long =
        ((value.toLong() + divisor - 1) / divisor).coerceAtLeast(1L)

    private const val MAX_SAMPLE = 4096
}

/**
 * 解码一页图片：
 * - 采样同时约束目标宽度、总字节上限（约 12MB）与长边（8192），超长条漫也不会 OOM；
 * - API 28+ 优先 [ImageDecoder] 单次解码（在 header 回调里设采样，并把 EXIF 方向交给它处理）；
 * - 任何异常/不支持的格式回退到 BitmapFactory + EXIF 旋转的兼容路径（API<28 只走兼容路径）。
 */
internal fun decodePage(
    bytes: ByteArray,
    targetWidth: Int,
    offset: Int = 0,
    length: Int = bytes.size - offset,
): Bitmap? {
    if (length <= 0) return null

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        decodeWithImageDecoder(bytes, targetWidth, offset, length)?.let { return it }
    }
    return decodeWithBitmapFactory(bytes, targetWidth, offset, length)
}

/** API 28+：单次解码，省掉 bounds 预解码 + 旋转拷贝；EXIF 方向由 decoder 自动处理。 */
private fun decodeWithImageDecoder(
    bytes: ByteArray,
    targetWidth: Int,
    offset: Int,
    length: Int,
): Bitmap? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
    return try {
        // slice() 让 buffer 的 position=0、limit=length，ImageDecoder 只看到页图这一段。
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes, offset, length).slice())
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val size = info.size
            val sample = PageImageSampling.sampleSize(size.width, size.height, targetWidth)
            if (sample > 1) decoder.setTargetSampleSize(sample)
            // 统一用软件位图：与 BitmapFactory 路径行为一致，也便于后续做像素/Canvas 操作。
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (t: Throwable) {
        null
    }
}

/** 兼容路径：BitmapFactory 两趟解码（先 bounds 再采样），JPEG 额外按 EXIF 旋转。 */
private fun decodeWithBitmapFactory(
    bytes: ByteArray,
    targetWidth: Int,
    offset: Int,
    length: Int,
): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, offset, length, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width <= 0 || height <= 0) return null

    val sample = PageImageSampling.sampleSize(width, height, targetWidth)
    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val bitmap = BitmapFactory.decodeByteArray(bytes, offset, length, options) ?: return null
    if (!isJpeg(bytes, offset)) return bitmap

    val degrees = runCatching {
        when (ExifInterface(ByteArrayInputStream(bytes, offset, length)).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
    }.getOrDefault(0f)
    if (degrees == 0f) return bitmap
    return runCatching {
        val matrix = Matrix().apply { postRotate(degrees) }
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }.getOrElse { bitmap }.also { rotated ->
        if (rotated !== bitmap) bitmap.recycle()
    }
}

/** 渲染 PDF 页：宽高双重 clamp，避免超长页/超大页 OOM。 */
internal fun renderPdfPage(renderer: PdfRenderer, index: Int, targetWidth: Int): Bitmap? {
    if (index < 0 || index >= renderer.pageCount) return null
    var opened: PdfRenderer.Page? = null
    return try {
        val page = renderer.openPage(index)
        opened = page
        val pageWidth = page.width.coerceAtLeast(1)
        val pageHeight = page.height.coerceAtLeast(1)
        val target = targetWidth.coerceIn(240, 4096)
        val scale = target.toDouble() / pageWidth
        var width = (pageWidth * scale).toInt().coerceAtLeast(1)
        var height = (pageHeight * scale).toInt().coerceAtLeast(1)

        val maxSide = 8192
        if (width > maxSide || height > maxSide) {
            val shrink = min(maxSide.toDouble() / width, maxSide.toDouble() / height)
            width = (width * shrink).toInt().coerceAtLeast(1)
            height = (height * shrink).toInt().coerceAtLeast(1)
        }
        val pixels = width.toLong() * height.toLong()
        if (pixels > PageIndexing.MAX_DECODE_PIXELS) {
            val shrink = sqrt(PageIndexing.MAX_DECODE_PIXELS.toDouble() / pixels)
            width = (width * shrink).toInt().coerceAtLeast(1)
            height = (height * shrink).toInt().coerceAtLeast(1)
        }

        val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        bitmap
    } catch (t: Exception) {
        null
    } finally {
        runCatching { opened?.close() }
    }
}

internal val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "avif", "heic", "heif")

/**
 * 自然排序：目录优先按目录名比较，文件名中的数字按数值比较
 * （`2.jpg` 排在 `10.jpg` 前面）。测试也依赖这一行为，修改前请同步 test。
 */
object PageNameComparator : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        val ai = a.lastIndexOf('/')
        val bi = b.lastIndexOf('/')
        val adLen = if (ai >= 0) ai else 0
        val bdLen = if (bi >= 0) bi else 0
        val minDir = min(adLen, bdLen)
        for (k in 0 until minDir) {
            val ca = a[k].lowercaseChar()
            val cb = b[k].lowercaseChar()
            if (ca != cb) return ca.compareTo(cb)
        }
        if (adLen != bdLen) return adLen.compareTo(bdLen)
        var i = ai + 1
        var j = bi + 1
        val aLen = a.length
        val bLen = b.length
        while (i < aLen && j < bLen) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ni = i
                while (ni < aLen && a[ni].isDigit()) ni++
                var nj = j
                while (nj < bLen && b[nj].isDigit()) nj++
                var za = i
                while (za < ni && a[za] == '0') za++
                var zb = j
                while (zb < nj && b[zb] == '0') zb++
                val la = ni - za
                val lb = nj - zb
                if (la != lb) return la.compareTo(lb)
                for (k in 0 until la) {
                    val da = a[za + k]
                    val db = b[zb + k]
                    if (da != db) return da.compareTo(db)
                }
                i = ni
                j = nj
            } else {
                val la = ca.lowercaseChar()
                val lb = cb.lowercaseChar()
                if (la != lb) return la.compareTo(lb)
                i++
                j++
            }
        }
        return (aLen - i).compareTo(bLen - j).let { if (it != 0) it else a.compareTo(b) }
    }
}
