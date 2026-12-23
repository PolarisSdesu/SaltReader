package moe.gbxin.saltreader.data

import java.util.Locale
import kotlin.math.min

/**
 * 书架条目：单本书或按系列自动聚合的智能文件夹。
 */
sealed interface ShelfItem {
    val key: String
    val title: String
    val books: List<ComicBook>

    data class Single(val book: ComicBook) : ShelfItem {
        override val key: String get() = book.id
        override val title: String get() = book.title
        override val books: List<ComicBook> get() = listOf(book)
    }

    data class Folder(
        override val key: String,
        override val title: String,
        override val books: List<ComicBook>,
        val coverBook: ComicBook,
    ) : ShelfItem {
        val finishedCount: Int get() = books.count { it.finished }
        val totalSizeBytes: Long get() = books.sumOf { it.sizeBytes }
        val averageProgress: Float
            get() = if (books.isEmpty()) 0f else books.sumOf { it.progress.toDouble() }.toFloat() / books.size
        val hasProgress: Boolean
            get() = books.any { it.finished || it.currentPage > 0 || it.progressOffset > 0L }
    }
}

/**
 * 智能文件夹分组器（纯逻辑，可在 JVM 单元测试）：
 *
 * 1. 先从书名提取稳定的系列前缀（去掉首尾空白、卷/话/章/Vol/Ch 编号、末尾数字区间、
 *    「特典」/括号附注等后缀）；
 * 2. 对仍有前缀包含关系的系列做边界安全合并（如 `通往夏天的隧道，再见的出口。` 与
 *    `通往夏天的隧道，再见的出口。「特典」`）；
 * 3. 对剩余单本按规范化书名排序后检查相邻项的最长公共前缀，若在清晰分隔边界（空格/标点/括号）
 *    处截断且前缀足够长，则归为同一系列；
 * 4. 仅将 ≥2 本的系列折叠为 [ShelfItem.Folder]，文件夹内按 [PageNameComparator] 自然序排列，
 *    封面优先取最近阅读的卷（否则取第一卷）。
 */
object SmartFolderGrouper {
    private val LEADING_EXTENSION = Regex("(?i)\\.(?:epub|cbz|zip|pdf|mobi|azw3|azw)$")

    // 末尾的 "+ 加筆" / "+ 特典" 等附加说明（前面通常有空白）
    private val TRAILING_PLUS_CLAUSE = Regex("""\s+[+＋&]\s*[^+＋&]{1,24}$""")

    // 末尾括号/书名号附注：「特典」、（上）、[01]、(Vol.1) 等
    private val TRAILING_BRACKET_TAG = Regex(
        """\s*(?:「[^」]{1,24}」|『[^』]{1,24}』|【[^】]{1,24}】|（[^）]{1,24}）|\([^)]{1,24}\)|\[[^\]]{1,24}\]|《[^》]{1,24}》)$""",
    )

    // 中日文卷/话/回/章编号（如 " 卷 01"、" 話 021-025"、" 第03卷"、" 話 115-118 + 加筆"）
    private val CJK_VOLUME_SUFFIX = Regex(
        """(?:\s*[-_·—–:：]?\s*)(?:第\s*)?(?:卷|巻|話|话|回|章|集|部|册|冊|期|篇|幕)\s*\d+(?:\s*[-~～到至]\s*\d+)?(?:\s*[+＋&].*)?$""",
    )

    // 中文序数卷标（如 " 第一卷"、" 第十二话"）
    private val CJK_ORDINAL_VOLUME_SUFFIX = Regex(
        """(?:\s*[-_·—–:：]?\s*)第\s*[\d一二三四五六七八九十百千两兩]+\s*(?:卷|巻|話|话|回|章|集|部|册|冊|期|篇|幕)(?:\s+.*)?$""",
    )

    // 英文卷/话编号（如 " Vol.01"、" v02"、" Ch. 12-15"、" #03"）
    private val LATIN_VOLUME_SUFFIX = Regex(
        """(?i)(?:\s*[-_·—–:：]?\s*)(?:vol(?:ume)?|ch(?:apter)?|ep(?:isode)?|part|pt|book|bk|v|c|#)\.?\s*\d+(?:\s*[-~]\s*\d+)?(?:\s*[+＋&].*)?$""",
    )

    // 末尾纯数字/区间（如 " 01"、" - 02"、" 001-005"）
    private val TRAILING_NUMBER_SUFFIX = Regex(
        """(?:\s+|[-_·—–]\s*)\d+(?:\s*[-~～]\s*\d+)?(?:\s*[上中下前後])?$""",
    )

    // 末尾孤立卷/话关键字（用于清洗多本书共同前缀末尾残留的 " 卷" / " Vol"）
    private val TRAILING_MARKER_WORD = Regex(
        """(?i)(?:\s+|[-_·—–:：]\s*)(?:第|卷|巻|話|话|回|章|集|部|册|冊|期|篇|幕|vol(?:ume)?\.?|ch(?:apter)?\.?|ep(?:isode)?\.?|part|pt\.?|book|v|c|#)$""",
    )

    // 末尾上/中/下/前/后分册标
    private val TRAILING_PART_SUFFIX = Regex("""(?:\s+|[-_·—–]\s*)[上中下前後](?:卷|册|冊|篇)?$""")

    private val SUFFIX_PATTERNS = arrayOf(
        TRAILING_PLUS_CLAUSE,
        TRAILING_BRACKET_TAG,
        CJK_VOLUME_SUFFIX,
        CJK_ORDINAL_VOLUME_SUFFIX,
        LATIN_VOLUME_SUFFIX,
        TRAILING_NUMBER_SUFFIX,
        TRAILING_PART_SUFFIX,
    )

    private val MULTI_SPACE = Regex("""[\s\u3000]+""")
    private val TRAILING_SEPARATORS = charArrayOf(' ', '\t', '\u3000', '-', '_', '·', '—', '–', ':', '：', '/', '|')

    private val BOUNDARY_FOLLOWERS = setOf(
        ' ', '\t', '\u3000', '-', '_', '·', '—', '–', ':', '：', '/', '|', '+', '＋', '~', '～',
        '「', '『', '【', '（', '(', '[', '《', '<', '#',
    )

    private val TERMINAL_PUNCTUATION = setOf('。', '！', '？', '!', '?', '」', '』', '】', '）', ')', ']', '》')

    /** 提取干净的系列名称（保留原有大小写与书名自带句末标点）。 */
    fun extractSeriesName(rawTitle: String): String {
        var current = cleanTitle(rawTitle)
        if (current.isEmpty()) return ""

        // 迭代剥离末尾附注/卷号，最多 4 轮避免死循环。
        repeat(4) {
            val next = stripOneSuffix(current)
            if (next == current || next.isEmpty()) return@repeat
            current = next
        }
        return current.trimEnd(*TRAILING_SEPARATORS).ifEmpty { cleanTitle(rawTitle) }
    }

    /** 按系列聚合书单，并按指定的排序方式与升降序输出书架条目。 */
    fun group(
        books: List<ComicBook>,
        sort: LibrarySort,
        ascending: Boolean,
    ): List<ShelfItem> {
        if (books.isEmpty()) return emptyList()

        // 阶段 1：按提取出的系列规范化 key 初步分组。
        val buckets = LinkedHashMap<String, MutableList<ComicBook>>()
        val displayNames = HashMap<String, String>()
        for (book in books) {
            val stem = extractSeriesName(book.title)
            val key = normalizeKey(stem)
            buckets.getOrPut(key) { ArrayList() }.add(book)
            displayNames.putIfAbsent(key, stem)
        }

        // 阶段 2：前缀包含合并（短系列名作为前缀，完整匹配到长系列名并紧跟清晰分隔边界）。
        val sortedKeys = buckets.keys.sortedBy { it.length }
        val strongFlags = BooleanArray(sortedKeys.size) { isStrongPrefix(sortedKeys[it]) }
        val mergedInto = HashMap<String, String>()
        for (i in sortedKeys.indices) {
            val longKey = sortedKeys[i]
            if (longKey in mergedInto) continue
            for (j in 0 until i) {
                if (!strongFlags[j]) continue
                val shortKey = sortedKeys[j]
                if (shortKey in mergedInto) continue
                if (isCleanPrefixMatch(shortKey, longKey)) {
                    mergedInto[longKey] = shortKey
                    break
                }
            }
        }
        if (mergedInto.isNotEmpty()) {
            for ((from, target) in mergedInto) {
                val moved = buckets.remove(from) ?: continue
                buckets.getOrPut(target) { ArrayList() }.addAll(moved)
            }
        }

        // 阶段 3：对仍为单本的条目做相邻最长公共前缀聚类（兜底覆盖非标准后缀命名）。
        val singletons = buckets.entries.filter { it.value.size == 1 }.map { (key, list) ->
            val book = list.first()
            val cleaned = cleanTitle(book.title)
            SingletonEntry(key, book, cleaned, normalizeKey(cleaned))
        }
        if (singletons.size >= 2) {
            val ordered = singletons.sortedBy { it.normalizedTitle }
            var cursor = 0
            while (cursor + 1 < ordered.size) {
                val lcp = cleanCommonPrefix(ordered[cursor].cleanedTitle, ordered[cursor + 1].cleanedTitle)
                val lcpKey = normalizeKey(lcp)
                if (lcpKey.isNotEmpty() && isStrongPrefix(lcpKey)) {
                    var end = cursor + 2
                    while (end < ordered.size) {
                        if (!isCleanPrefixMatch(lcpKey, ordered[end].normalizedTitle)) break
                        end++
                    }
                    val cluster = ArrayList<ComicBook>(end - cursor)
                    for (k in cursor until end) {
                        val entry = ordered[k]
                        buckets.remove(entry.key)
                        cluster.add(entry.book)
                    }
                    buckets.getOrPut(lcpKey) { ArrayList() }.addAll(cluster)
                    displayNames.putIfAbsent(lcpKey, lcp)
                    cursor = end
                } else {
                    cursor++
                }
            }
        }

        // 阶段 4：构建单本 / 文件夹条目。
        val items = ArrayList<ShelfItem>(buckets.size)
        for ((key, members) in buckets) {
            if (members.size == 1) {
                items.add(ShelfItem.Single(members.first()))
            } else {
                val orderedMembers = members.sortedWith { a, b ->
                    PageNameComparator.compare(cleanTitle(a.title), cleanTitle(b.title))
                }
                val folderTitle = resolveFolderTitle(orderedMembers, displayNames[key].orEmpty())
                val coverBook = orderedMembers
                    .filter { it.lastReadAt != null }
                    .maxByOrNull { it.lastReadAt ?: Long.MIN_VALUE }
                    ?: orderedMembers.first()
                items.add(
                    ShelfItem.Folder(
                        key = "folder:$key",
                        title = folderTitle,
                        books = orderedMembers,
                        coverBook = coverBook,
                    ),
                )
            }
        }

        val comparator = comparatorFor(sort)
        return items.sortedWith(if (ascending) comparator else comparator.reversed())
    }

    private fun resolveFolderTitle(members: List<ComicBook>, fallback: String): String {
        val titles = members.map { cleanTitle(it.title) }
        var prefix = titles.first()
        for (i in 1 until titles.size) {
            prefix = rawCommonPrefix(prefix, titles[i])
            if (prefix.isEmpty()) break
        }
        val cleaned = polishPrefix(prefix)
        return when {
            cleaned.isNotEmpty() && isStrongPrefix(normalizeKey(cleaned)) -> cleaned
            fallback.isNotEmpty() -> fallback
            else -> titles.first()
        }
    }

    private data class SingletonEntry(
        val key: String,
        val book: ComicBook,
        val cleanedTitle: String,
        val normalizedTitle: String,
    )

    private fun stripOneSuffix(text: String): String {
        for (regex in SUFFIX_PATTERNS) {
            val stripped = regex.replace(text, "").trimEnd(*TRAILING_SEPARATORS)
            if (stripped != text && stripped.isNotEmpty()) {
                return stripped
            }
        }
        return text
    }

    private fun cleanCommonPrefix(a: String, b: String): String {
        val raw = rawCommonPrefix(a, b)
        if (raw.isEmpty()) return ""
        val nextA = a.getOrNull(raw.length)
        val nextB = b.getOrNull(raw.length)
        val lastChar = raw.last()
        val atBoundary = lastChar in BOUNDARY_FOLLOWERS ||
            lastChar in TERMINAL_PUNCTUATION ||
            nextA == null || nextB == null ||
            nextA in BOUNDARY_FOLLOWERS || nextB in BOUNDARY_FOLLOWERS
        val trimmed = if (atBoundary) {
            raw
        } else {
            // 回退到最后一个清晰分隔符（如空格或连字符），避免把两个无关书名从词中截断。
            val cut = raw.indexOfLast { it in BOUNDARY_FOLLOWERS || it in TERMINAL_PUNCTUATION }
            if (cut < 0) return ""
            if (raw[cut] in TERMINAL_PUNCTUATION) raw.substring(0, cut + 1) else raw.substring(0, cut)
        }
        return polishPrefix(trimmed)
    }

    private fun polishPrefix(prefix: String): String {
        var current = prefix.trimEnd(*TRAILING_SEPARATORS)
        // 如果公共前缀末尾还粘着半截数字（例如 "书名 01" 与 "书名 08" 的公共前缀 "书名 0"），裁掉尾部数字。
        val withoutTrailingDigits = current.trimEnd { it.isDigit() }
        if (withoutTrailingDigits.length < current.length &&
            withoutTrailingDigits.isNotEmpty() &&
            withoutTrailingDigits.last() in BOUNDARY_FOLLOWERS
        ) {
            current = withoutTrailingDigits.trimEnd(*TRAILING_SEPARATORS)
        }
        // 再剥离末尾孤立的 " 卷" / " 話" / " Vol" 等标识词。
        repeat(2) {
            val next = TRAILING_MARKER_WORD.replace(current, "").trimEnd(*TRAILING_SEPARATORS)
            if (next == current || next.isEmpty()) return@repeat
            current = next
        }
        return current
    }

    private fun rawCommonPrefix(a: String, b: String): String {
        val limit = min(a.length, b.length)
        var i = 0
        while (i < limit && a[i].lowercaseChar() == b[i].lowercaseChar()) i++
        return a.substring(0, i)
    }

    private fun isCleanPrefixMatch(shortKey: String, longKey: String): Boolean {
        if (longKey.length <= shortKey.length || !longKey.startsWith(shortKey)) return false
        val lastOfShort = shortKey.last()
        val nextChar = longKey[shortKey.length]
        return lastOfShort in TERMINAL_PUNCTUATION ||
            nextChar in BOUNDARY_FOLLOWERS ||
            nextChar.isDigit()
    }

    /** 防止 "我的"、"The" 这类过短前缀把完全无关的书误合在一起。 */
    private fun isStrongPrefix(normalizedKey: String): Boolean {
        if (normalizedKey.isEmpty()) return false
        val cjkCount = normalizedKey.count(::isCjkChar)
        return cjkCount >= 2 || normalizedKey.length >= 4
    }

    private fun isCjkChar(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF ||
            code in 0x3400..0x4DBF ||
            code in 0x3040..0x30FF ||
            code in 0xAC00..0xD7AF
    }

    private fun cleanTitle(raw: String): String =
        LEADING_EXTENSION.replace(raw.trim(), "").trim()

    private fun normalizeKey(text: String): String =
        MULTI_SPACE.replace(text.trim(), " ").lowercase(Locale.ROOT)

    private fun comparatorFor(sort: LibrarySort): Comparator<ShelfItem> = when (sort) {
        LibrarySort.RECENT -> compareBy { item ->
            when (item) {
                is ShelfItem.Single -> item.book.lastReadAt ?: item.book.addedAt
                is ShelfItem.Folder -> item.books.maxOf { it.lastReadAt ?: it.addedAt }
            }
        }
        LibrarySort.ADDED -> compareBy { item ->
            when (item) {
                is ShelfItem.Single -> item.book.addedAt
                is ShelfItem.Folder -> item.books.maxOf { it.addedAt }
            }
        }
        LibrarySort.TITLE -> compareBy { it.title }
        LibrarySort.PROGRESS -> compareBy { item ->
            when (item) {
                is ShelfItem.Single -> item.book.progress
                is ShelfItem.Folder -> item.averageProgress
            }
        }
    }
}
