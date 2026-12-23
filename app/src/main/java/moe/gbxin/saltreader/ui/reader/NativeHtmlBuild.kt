package moe.gbxin.saltreader.ui.reader

/** 章节 HTML -> Rust 排版输入：去除重型负载、抽取行内图片、拼装 JNI 参数。 */

import android.graphics.Paint
import android.graphics.Typeface
import android.text.Html
import android.util.Base64
import moe.gbxin.saltreader.BuildConfig
import moe.gbxin.saltreader.data.EbookChapter
import moe.gbxin.saltreader.data.NativeTextLayout

private val IMG_TAG_REGEX = Regex("(?is)<img\\b[^>]*>")
private val DATA_URI_REGEX = Regex(
    "src=\"data:image/([A-Za-z0-9.+-]+);base64,([A-Za-z0-9+/=\\r\\n]+)\"",
    RegexOption.IGNORE_CASE,
)
private val SAMPLE_IMG_REGEX = Regex("(?is)<img[^>]{0,160}>")

/**
 * 章节预处理缓存：字号/行距/页边距变更时跳过全书 Html.fromHtml 与 Base64 解码，
 * 仅在章节引用或屏幕密度变化时重建。
 */
private class NativePreparedBook(
    val chaptersRef: List<EbookChapter>,
    val imageDensity: Float,
    val codePoints: IntArray,
    val imageRefs: List<ImageRef>,
    val imageAspects: FloatArray,
    val imageWidths: FloatArray,
    val htmlChapters: Array<String>,
    val chapterOrigIndices: List<Int>,
)

@Volatile
private var cachedPreparedBook: NativePreparedBook? = null

private fun prepareNativeBook(
    chapters: List<EbookChapter>,
    imageDensity: Float,
): NativePreparedBook {
    cachedPreparedBook?.let { cached ->
        if (cached.chaptersRef === chapters && cached.imageDensity == imageDensity) {
            return cached
        }
    }
    val text = buildString {
        for (chapter in chapters) {
            val body = chapterPlainText(chapter).trim()
            if (body.isBlank()) continue
            val title = chapter.title?.trim().orEmpty()
            if (title.isNotEmpty() && chapter.showHeading) {
                append(title)
                append('\n')
            }
            append(body)
            append("\n\n")
        }
    }.trim()

    val codePointList = ArrayList<Int>(1024)
    val seen = HashSet<Int>(2048)
    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        if (seen.add(codePoint)) codePointList.add(codePoint)
        index += Character.charCount(codePoint)
    }

    val imageRefs = ArrayList<ImageRef>()
    val imageAspects = ArrayList<Float>()
    val imageWidths = ArrayList<Float>()
    val htmlChapters = ArrayList<String>(chapters.size)
    val chapterOrigIndices = ArrayList<Int>(chapters.size)
    for ((chapterPosition, chapter) in chapters.withIndex()) {
        val imagesBeforeChapter = imageRefs.size
        // image-only（彩页）章节也要参与：它们的正文就是插图，跳过会丢掉整章插画。
        val withImages = if (chapter.html.contains("data:image", ignoreCase = true)) {
            // 保留原 <img> 的 class/style（脚注/封面/插图类名决定内联还是块级），
            // 只把 data URI 换成 data-salt-img 占位。
            chapter.html.replace(IMG_TAG_REGEX) { match ->
                val tag = match.value
                val dataMatch = DATA_URI_REGEX.find(tag)
                if (dataMatch == null) {
                    tag
                } else {
                    val payload = dataMatch.groupValues[2]
                    val bytes = runCatching { Base64.decode(payload, Base64.DEFAULT) }.getOrNull()
                    if (bytes == null) {
                        tag
                    } else {
                        val id = imageRefs.size
                        imageRefs.add(ImageRef(chapterPosition, id - imagesBeforeChapter))
                        val info = imageInfo(bytes)
                        imageAspects.add(info.first)
                        // WebView 的 max-width: 图片原始 CSS 宽度 × density；0 表示不限。
                        imageWidths.add(info.second * imageDensity)
                        tag.replaceRange(dataMatch.range, "data-salt-img=\"$id\"")
                    }
                }
            }
        } else {
            chapter.html
        }
        val body = withImages.stripHeavyPayloads()
        if (body.isBlank()) continue
        val title = chapter.title?.trim().orEmpty()
        val addHeading = !chapter.imageOnly && title.isNotEmpty() && chapter.showHeading &&
            !body.contains(title, ignoreCase = true)
        chapterOrigIndices += chapterPosition
        htmlChapters += if (addHeading) {
            // 与 WebView 自动章节标题一致：使用 #book h2.chapter-heading 的紧凑间距。
            "<h2 class=\"chapter-heading\">${title.escapeHtml()}</h2>$body"
        } else {
            body
        }
    }
    return NativePreparedBook(
        chaptersRef = chapters,
        imageDensity = imageDensity,
        codePoints = codePointList.toIntArray(),
        imageRefs = imageRefs,
        imageAspects = imageAspects.toFloatArray(),
        imageWidths = imageWidths.toFloatArray(),
        htmlChapters = htmlChapters.toTypedArray(),
        chapterOrigIndices = chapterOrigIndices,
    ).also { cachedPreparedBook = it }
}

/** 章节 HTML → 纯文本（Rust 排版只吃纯文本）。 */
internal fun chapterPlainText(chapter: EbookChapter): String {
    if (chapter.imageOnly) return ""
    val text = runCatching {
        Html.fromHtml(chapter.html, Html.FROM_HTML_MODE_LEGACY).toString()
    }.getOrElse { chapter.html.replace(Regex("<[^>]+>"), "") }
    return text
        .replace('\u00A0', ' ')
        .lines()
        .map { it.trimEnd() }
        .joinToString("\n")
        .trim('\n', ' ')
}

internal fun buildNativePageSet(
    chapters: List<EbookChapter>,
    width: Float,
    height: Float,
    fontSizePx: Float,
    lineHeightFactor: Float,
    typeface: Typeface,
    contentLeftPx: Float = 0f,
    contentWidthPx: Float = 1f,
    topPadPx: Float = 0f,
    bottomPadPx: Float = 0f,
    contentHeightPx: Float = 1f,
    imageFullWidth: Boolean = false,
    fullPageWidth: Float = 1f,
    imageMaxHeightRatio: Float = 0.92f,
    imagePlaceholder: String = "［图片］",
    imageDensity: Float = 1f,
    monoAdvanceEm: Float = 0.6f,
): NativePageSet? {
    if (!NativeTextLayout.isAvailable) return null
    val token = nativeParserToken.incrementAndGet()
    val prepared = prepareNativeBook(chapters, imageDensity)
    if (prepared.codePoints.isEmpty() || prepared.htmlChapters.isEmpty()) {
        return NativePageSet(emptyList())
    }

    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = fontSizePx
        this.typeface = typeface
    }
    // 等宽字宽：行内代码/代码块用 Typeface.MONOSPACE 绘制，断行必须用同一字宽，
    // 否则 Rust 会按偏宽的估值提前折行，Kotlin 再把短行两端对齐 → 出现夸张空隙。
    val measuredMonoEm = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = fontSizePx
        this.typeface = Typeface.MONOSPACE
    }.let { monoPaint ->
        (monoPaint.measureText("0000") / 4f / fontSizePx).takeIf { it.isFinite() && it > 0.2f }
            ?: 0.6f
    }
    val codePoints = prepared.codePoints
    val charBuf = CharArray(2)
    val advances = FloatArray(codePoints.size) { i ->
        val codePoint = codePoints[i]
        val charCount = Character.toChars(codePoint, charBuf, 0)
        val measured = paint.measureText(charBuf, 0, charCount)
        // 自定义/系统字体缺少 CJK 字形时，measureText 可能给出 0 或极小值，
        // 会直接导致 Rust 认为一行能塞下整段文字。宽字符给一个全角下限。
        val isWide = codePoint in 0x2E80..0x9FFF || codePoint in 0xF900..0xFAFF ||
            codePoint in 0xFF00..0xFF60 || codePoint in 0x20000..0x2FFFD
        when {
            !measured.isFinite() || measured <= 0f ->
                if (isWide) fontSizePx else fontSizePx * 0.55f
            // CJK 字形回退到系统字体时，实测宽度可能比真实绘制窄，统一按全角宽度排版。
            isWide -> maxOf(measured, fontSizePx)
            else -> measured
        }
    }

    val imageRefs = prepared.imageRefs
    val imageAspects = prepared.imageAspects
    val imageWidths = prepared.imageWidths
    val htmlChapters = prepared.htmlChapters
    val chapterOrigIndices = prepared.chapterOrigIndices
    if (BuildConfig.DEBUG) {
        android.util.Log.i(
            "SaltReaderNative",
            "images extracted=${imageRefs.size}; " +
                "sample=${
                    htmlChapters.firstOrNull()?.let { html ->
                        SAMPLE_IMG_REGEX.find(html)?.value ?: "(no img)"
                    }
                }",
        )
    }

    return runCatching {
        val startedAt = System.nanoTime()
        val raw = NativeTextLayout.paginateHtml(
            htmlChapters,
            width,
            height,
            fontSizePx,
            lineHeightFactor,
            codePoints,
            advances,
            imageAspects,
            imageWidths,
            imageFullWidth,
            fullPageWidth,
            imageMaxHeightRatio,
            imagePlaceholder,
            measuredMonoEm,
        )
        var chapterStartPages: List<Int> = emptyList()
        val pagePayload = if (!raw.isNullOrEmpty() && raw[0] == '\u001E') {
            val sep = raw.indexOf('\u001F')
            if (sep > 0) {
                val header = raw.substring(1, sep)
                val rawStarts = if (header.isEmpty()) emptyList() else header.split(',').mapNotNull { it.toIntOrNull() }
                if (rawStarts.isNotEmpty() && chapters.isNotEmpty()) {
                    val mapped = IntArray(chapters.size) { -1 }
                    for (idx in rawStarts.indices) {
                        val origIdx = chapterOrigIndices.getOrNull(idx) ?: break
                        mapped[origIdx] = rawStarts[idx]
                    }
                    var last = 0
                    for (i in mapped.indices) {
                        if (mapped[i] >= 0) last = mapped[i] else mapped[i] = last
                    }
                    chapterStartPages = mapped.toList()
                }
                raw.substring(sep + 1)
            } else {
                raw
            }
        } else {
            raw
        }
        val pages = if (pagePayload.isNullOrEmpty()) {
            emptyList()
        } else {
            pagePayload.split('\u0000').map { page -> page.split('\n').map(::decodeNativeLine) }
        }
        android.util.Log.i(
            "SaltReaderNative",
            "paginate ${htmlChapters.size} chapters -> ${pages.size} pages in " +
                "${(System.nanoTime() - startedAt) / 1_000_000}ms (token=$token)",
        )
        NativePageSet(
            pages, imageRefs, imageAspects.toList(), imageWidths.toList(),
            contentLeftPx, contentWidthPx, topPadPx, bottomPadPx, contentHeightPx,
            chapterStartPages,
        )
    }.getOrElse {
        android.util.Log.w("SaltReaderNative", "native paginate failed (token=$token)", it)
        null
    }
}

/**
 * 两端对齐：按 Blink 的可拉伸边界（空格之后、CJK 两侧）拉开间距，
 * 最后一行由 Rust 标记为左对齐，不参与拉伸。
 *
 * 这段逻辑在 Canvas 的 draw lambda 里，每次重绘都会跑一遍；一页 20 行 × 25 字意味着每帧
 * 上千次 `measureText` + `substring`。这里把「切簇 + 量宽 + 数边界」的结果按行缓存，
 * 绘制端仍然逐簇 `drawText`，渲染结果与逐帧重算完全一致，只是不再重复测量。
 */
