package moe.gbxin.saltreader.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LibraryLayout { GRID, COVER_ONLY, LIST }

/** Font size for the reflowable (text EPUB) reader. */
const val READER_FONT_SIZE_MIN_SP = 14
const val READER_FONT_SIZE_MAX_SP = 28
const val READER_FONT_SIZE_DEFAULT_SP = 16

/** Line height multiplier for the reflowable (text EPUB) reader. */
const val READER_LINE_HEIGHT_MIN = 1.2f
const val READER_LINE_HEIGHT_MAX = 2.4f
const val READER_LINE_HEIGHT_DEFAULT = 1.8f

/** Horizontal page margin (dp) for the reflowable (text EPUB) reader, WeChat-Reading style. */
const val READER_PAGE_MARGIN_MIN = 16
const val READER_PAGE_MARGIN_MAX = 44
const val READER_PAGE_MARGIN_DEFAULT = 30
const val READER_PROGRESS_LABEL_SIZE_MIN_SP = 10
const val READER_PROGRESS_LABEL_SIZE_MAX_SP = 16
const val READER_PROGRESS_LABEL_SIZE_DEFAULT_SP = 12
const val READER_PAGE_INDICATOR_SIZE_MIN_SP = 10
const val READER_PAGE_INDICATOR_SIZE_MAX_SP = 16
const val READER_PAGE_INDICATOR_SIZE_DEFAULT_SP = 10

/** 文字书阅读器可选的字体类型；"自定义"具体用哪一款字体由 [AppSettings.readerCustomFont] 决定。 */
enum class ReaderFontFamily {
    /** 黑体 / 无衬线：阅读器的默认选择。 */
    HEI,
    /** 宋体 / 衬线：中文小说的传统排版。 */
    SONG,
    /** 用户在"字体设置"里选定的字体。 */
    CUSTOM,
}

/** Book-card metadata label font size. */
const val LIBRARY_META_TEXT_MIN_SP = 10
const val LIBRARY_META_TEXT_MAX_SP = 18
const val LIBRARY_META_TEXT_DEFAULT_SP = 12

val DEFAULT_LIBRARY_META_FIELDS: Set<LibraryMetaField> =
    setOf(LibraryMetaField.FORMAT, LibraryMetaField.PAGES, LibraryMetaField.SIZE)

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val amoledBlack: Boolean = false,
    val readerMode: ReaderMode = ReaderMode.PAGED,
    val readingDirection: ReadingDirection = ReadingDirection.LTR,
    val readerBackground: ReaderBackground = ReaderBackground.AUTO,
    val customBackgroundColor: Long = 0xFFFDFCFF,
    val keepScreenOn: Boolean = true,
    /** 调试模式：阅读器叠加布局锚点、参数面板与 NATIVE/WEBVIEW 快捷切换。 */
    val debugMode: Boolean = false,
    /** 一旦通过关于页彩蛋解锁，Debug 菜单就持久显示（关闭调试模式也不会消失）。 */
    val debugUnlocked: Boolean = false,
    /** 文字书使用 Rust 原生排版渲染（实验性，绕过 WebView）。 */
    val nativeReader: Boolean = false,
    /** Bottom-right corner label while chrome is hidden: hidden / progress / page number. */
    val readerPageInfo: ReaderPageInfo = ReaderPageInfo.PAGES,
    val volumeKeyPaging: Boolean = true,
    val grayscale: Boolean = false,
    val invertColors: Boolean = false,
    /** Font size (sp) used by the text EPUB reader; always within [READER_FONT_SIZE_MIN_SP]..[READER_FONT_SIZE_MAX_SP]. */
    val readerFontSizeSp: Int = READER_FONT_SIZE_DEFAULT_SP,
    /** Line height multiplier used by the text EPUB reader; within [READER_LINE_HEIGHT_MIN]..[READER_LINE_HEIGHT_MAX]. */
    val readerLineHeight: Float = READER_LINE_HEIGHT_DEFAULT,
    /** Horizontal page margin (dp) of the text EPUB reader, within [READER_PAGE_MARGIN_MIN]..[READER_PAGE_MARGIN_MAX]. */
    val readerPageMarginDp: Int = READER_PAGE_MARGIN_DEFAULT,
    /** 图片是否全宽显示（忽略左右页边距）；false 时跟随页边距收缩。 */
    val readerImageFullWidth: Boolean = true,
    /** Font size (sp) of the "xx% · xx/xx" label under the resident progress slider. */
    val readerProgressLabelSizeSp: Int = READER_PROGRESS_LABEL_SIZE_DEFAULT_SP,
    /** Font size (sp) of the bottom-end page/progress indicator while the chrome is hidden. */
    val readerPageIndicatorSizeSp: Int = READER_PAGE_INDICATOR_SIZE_DEFAULT_SP,
    /** Lower-left battery icon + percentage while the chrome is hidden, next to the page indicator. */
    val readerBatteryIndicator: Boolean = true,
    /** Android 16 Live Update: show reading progress while the reader is in the background. */
    val readerLiveUpdate: Boolean = false,
    /** 文字书使用的字体类型。 */
    val readerFontFamily: ReaderFontFamily = ReaderFontFamily.HEI,
    /** "自定义"模式使用的字体；为空时跟随黑体。 */
    val readerCustomFont: ReaderFontRef? = null,
    /** 默认黑体替换字体；为空表示使用内置系统字体栈。 */
    val readerFontHei: ReaderFontRef? = null,
    /** 默认宋体替换字体；为空表示使用内置系统字体栈。 */
    val readerFontSong: ReaderFontRef? = null,
    /** 等宽字体（代码块）；为空表示使用内置等宽字体栈。 */
    val readerFontMono: ReaderFontRef? = null,
    /** 回退字体 1–3：首选字体缺字时按顺序使用，用于中英文/CJK 混排。 */
    val readerFontFallback1: ReaderFontRef? = null,
    val readerFontFallback2: ReaderFontRef? = null,
    val readerFontFallback3: ReaderFontRef? = null,
    /** 用户字体目录（持久化 SAF tree URI）。 */
    val readerFontDirectoryUri: String? = null,
    /** 字体目录的显示名，避免每次打开设置都去查 provider。 */
    val readerFontDirectoryLabel: String? = null,
    val libraryLayout: LibraryLayout = LibraryLayout.GRID,
    val libraryColumns: Int = 0,
    val libraryTitleSizeSp: Int = 20,
    val librarySortAscending: Boolean = false,
    val librarySort: LibrarySort = LibrarySort.RECENT,
    val libraryMetaVisible: Boolean = true,
    val libraryMetaTextSizeSp: Int = LIBRARY_META_TEXT_DEFAULT_SP,
    val libraryMetaFields: Set<LibraryMetaField> = DEFAULT_LIBRARY_META_FIELDS,
    /** 智能文件夹：将同系列多卷/多话书籍自动堆叠归类为文件夹。 */
    val librarySmartFolders: Boolean = true,
)

class SettingsRepository internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("saltreader_settings", Context.MODE_PRIVATE))

    private val _state = MutableStateFlow(read())
    val state: StateFlow<AppSettings> = _state.asStateFlow()

    private fun read(): AppSettings = AppSettings(
        themeMode = prefs.enum("theme_mode", ThemeMode.SYSTEM),
        dynamicColor = prefs.getBoolean("dynamic_color", true),
        amoledBlack = prefs.getBoolean("amoled_black", false),
        readerMode = prefs.enum("reader_mode", ReaderMode.PAGED),
        readingDirection = prefs.enum("reading_direction", ReadingDirection.LTR),
        readerBackground = prefs.enum("reader_background", ReaderBackground.AUTO),
        customBackgroundColor = prefs.getLong("custom_background_color", 0xFFFDFCFF),
        keepScreenOn = prefs.getBoolean("keep_screen_on", true),
        debugMode = prefs.getBoolean("debug_mode", false),
        debugUnlocked = prefs.getBoolean("debug_unlocked", false),
        nativeReader = prefs.getBoolean("native_reader_enabled", false),
        readerPageInfo = prefs.enum("reader_page_info", if (prefs.getBoolean("show_page_number", false)) ReaderPageInfo.PROGRESS else ReaderPageInfo.PAGES),
        volumeKeyPaging = prefs.getBoolean("volume_key_paging", true),
        grayscale = prefs.getBoolean("reader_grayscale", false),
        invertColors = prefs.getBoolean("reader_invert", false),
        readerFontSizeSp = prefs.getInt("reader_font_size", READER_FONT_SIZE_DEFAULT_SP)
            .coerceIn(READER_FONT_SIZE_MIN_SP, READER_FONT_SIZE_MAX_SP),
        readerLineHeight = prefs.getFloat("reader_line_height", READER_LINE_HEIGHT_DEFAULT)
            .coerceIn(READER_LINE_HEIGHT_MIN, READER_LINE_HEIGHT_MAX),
        readerPageMarginDp = prefs.getInt("reader_page_margin", READER_PAGE_MARGIN_DEFAULT)
            .coerceIn(READER_PAGE_MARGIN_MIN, READER_PAGE_MARGIN_MAX),
        readerImageFullWidth = prefs.getBoolean("reader_image_full_width", true),
        readerFontFamily = prefs.enum("reader_font_family", ReaderFontFamily.HEI),
        readerCustomFont = ReaderFontCodec.decode(prefs.getString("reader_font_custom", null)),
        readerFontHei = ReaderFontCodec.decode(prefs.getString("reader_font_hei", null)),
        readerFontSong = ReaderFontCodec.decode(prefs.getString("reader_font_song", null)),
        readerFontMono = ReaderFontCodec.decode(prefs.getString("reader_font_mono", null)),
        readerFontFallback1 = ReaderFontCodec.decode(prefs.getString("reader_font_fallback_1", null)),
        readerFontFallback2 = ReaderFontCodec.decode(prefs.getString("reader_font_fallback_2", null)),
        readerFontFallback3 = ReaderFontCodec.decode(prefs.getString("reader_font_fallback_3", null)),
        readerFontDirectoryUri = prefs.getString("reader_font_directory_uri", null),
        readerFontDirectoryLabel = prefs.getString("reader_font_directory_label", null),
        readerProgressLabelSizeSp = prefs.getInt("reader_progress_label_size", READER_PROGRESS_LABEL_SIZE_DEFAULT_SP)
            .coerceIn(READER_PROGRESS_LABEL_SIZE_MIN_SP, READER_PROGRESS_LABEL_SIZE_MAX_SP),
        readerPageIndicatorSizeSp = prefs.getInt("reader_page_indicator_size", READER_PAGE_INDICATOR_SIZE_DEFAULT_SP)
            .coerceIn(READER_PAGE_INDICATOR_SIZE_MIN_SP, READER_PAGE_INDICATOR_SIZE_MAX_SP),
        readerBatteryIndicator = prefs.getBoolean("reader_battery_indicator", true),
        readerLiveUpdate = prefs.getBoolean("reader_live_update", false),
        libraryLayout = when (prefs.getString("library_layout", LibraryLayout.GRID.name)) {
            "COVER_ONLY" -> LibraryLayout.COVER_ONLY
            "LIST" -> LibraryLayout.LIST
            else -> LibraryLayout.GRID
        },
        libraryColumns = prefs.getInt("library_columns", 0),
        libraryTitleSizeSp = prefs.getInt("library_title_size", 20),
        librarySortAscending = prefs.getBoolean("library_sort_ascending", false),
        librarySort = prefs.enum("library_sort", LibrarySort.RECENT),
        libraryMetaVisible = prefs.getBoolean("library_meta_visible", true),
        libraryMetaTextSizeSp = prefs.getInt("library_meta_text_size", LIBRARY_META_TEXT_DEFAULT_SP)
            .coerceIn(LIBRARY_META_TEXT_MIN_SP, LIBRARY_META_TEXT_MAX_SP),
        libraryMetaFields = parseMetaFields(
            prefs.getString("library_meta_fields", DEFAULT_LIBRARY_META_FIELDS.joinToString(",") { it.name }),
        ),
        librarySmartFolders = prefs.getBoolean("library_smart_folders", true),
    )

    /**
     * Applies [transform] and persists only the keys whose value actually changed.
     * The in-memory [state] always updates immediately so the UI reacts without waiting for disk.
     */
    fun update(transform: (AppSettings) -> AppSettings): Unit = synchronized(this) {
        val old = _state.value
        val next = transform(old).normalized()
        if (next == old) return@synchronized
        _state.value = next

        prefs.edit {
            if (next.themeMode != old.themeMode) putString("theme_mode", next.themeMode.name)
            if (next.dynamicColor != old.dynamicColor) putBoolean("dynamic_color", next.dynamicColor)
            if (next.amoledBlack != old.amoledBlack) putBoolean("amoled_black", next.amoledBlack)
            if (next.readerMode != old.readerMode) putString("reader_mode", next.readerMode.name)
            if (next.readingDirection != old.readingDirection) putString("reading_direction", next.readingDirection.name)
            if (next.readerBackground != old.readerBackground) putString("reader_background", next.readerBackground.name)
            if (next.customBackgroundColor != old.customBackgroundColor) {
                putLong("custom_background_color", next.customBackgroundColor)
            }
            if (next.keepScreenOn != old.keepScreenOn) putBoolean("keep_screen_on", next.keepScreenOn)
            if (next.debugMode != old.debugMode) putBoolean("debug_mode", next.debugMode)
            if (next.debugUnlocked != old.debugUnlocked) {
                putBoolean("debug_unlocked", next.debugUnlocked)
            }
            if (next.nativeReader != old.nativeReader) putBoolean("native_reader_enabled", next.nativeReader)
            if (next.readerPageInfo != old.readerPageInfo) putString("reader_page_info", next.readerPageInfo.name)
            if (next.volumeKeyPaging != old.volumeKeyPaging) putBoolean("volume_key_paging", next.volumeKeyPaging)
            if (next.readerLiveUpdate != old.readerLiveUpdate) {
                putBoolean("reader_live_update", next.readerLiveUpdate)
            }
            if (next.grayscale != old.grayscale) putBoolean("reader_grayscale", next.grayscale)
            if (next.invertColors != old.invertColors) putBoolean("reader_invert", next.invertColors)
            if (next.readerFontSizeSp != old.readerFontSizeSp) {
                putInt("reader_font_size", next.readerFontSizeSp)
            }
            if (next.readerLineHeight != old.readerLineHeight) {
                putFloat("reader_line_height", next.readerLineHeight)
            }
            if (next.readerPageMarginDp != old.readerPageMarginDp) {
                putInt("reader_page_margin", next.readerPageMarginDp)
            }
            if (next.readerImageFullWidth != old.readerImageFullWidth) {
                putBoolean("reader_image_full_width", next.readerImageFullWidth)
            }
            if (next.readerFontFamily != old.readerFontFamily) {
                putString("reader_font_family", next.readerFontFamily.name)
            }
            if (next.readerCustomFont != old.readerCustomFont) {
                putString("reader_font_custom", ReaderFontCodec.encode(next.readerCustomFont))
            }
            if (next.readerFontHei != old.readerFontHei) {
                putString("reader_font_hei", ReaderFontCodec.encode(next.readerFontHei))
            }
            if (next.readerFontSong != old.readerFontSong) {
                putString("reader_font_song", ReaderFontCodec.encode(next.readerFontSong))
            }
            if (next.readerFontMono != old.readerFontMono) {
                putString("reader_font_mono", ReaderFontCodec.encode(next.readerFontMono))
            }
            if (next.readerFontFallback1 != old.readerFontFallback1) {
                putString("reader_font_fallback_1", ReaderFontCodec.encode(next.readerFontFallback1))
            }
            if (next.readerFontFallback2 != old.readerFontFallback2) {
                putString("reader_font_fallback_2", ReaderFontCodec.encode(next.readerFontFallback2))
            }
            if (next.readerFontFallback3 != old.readerFontFallback3) {
                putString("reader_font_fallback_3", ReaderFontCodec.encode(next.readerFontFallback3))
            }
            if (next.readerFontDirectoryUri != old.readerFontDirectoryUri) {
                putString("reader_font_directory_uri", next.readerFontDirectoryUri)
            }
            if (next.readerFontDirectoryLabel != old.readerFontDirectoryLabel) {
                putString("reader_font_directory_label", next.readerFontDirectoryLabel)
            }
            if (next.readerBatteryIndicator != old.readerBatteryIndicator) {
                putBoolean("reader_battery_indicator", next.readerBatteryIndicator)
            }
            if (next.readerProgressLabelSizeSp != old.readerProgressLabelSizeSp) {
                putInt("reader_progress_label_size", next.readerProgressLabelSizeSp)
            }
            if (next.readerPageIndicatorSizeSp != old.readerPageIndicatorSizeSp) {
                putInt("reader_page_indicator_size", next.readerPageIndicatorSizeSp)
            }
            if (next.libraryLayout != old.libraryLayout) putString("library_layout", next.libraryLayout.name)
            if (next.libraryColumns != old.libraryColumns) putInt("library_columns", next.libraryColumns)
            if (next.libraryTitleSizeSp != old.libraryTitleSizeSp) putInt("library_title_size", next.libraryTitleSizeSp)
            if (next.librarySortAscending != old.librarySortAscending) {
                putBoolean("library_sort_ascending", next.librarySortAscending)
            }
            if (next.librarySort != old.librarySort) putString("library_sort", next.librarySort.name)
            if (next.libraryMetaVisible != old.libraryMetaVisible) {
                putBoolean("library_meta_visible", next.libraryMetaVisible)
            }
            if (next.libraryMetaTextSizeSp != old.libraryMetaTextSizeSp) {
                putInt("library_meta_text_size", next.libraryMetaTextSizeSp)
            }
            if (next.libraryMetaFields != old.libraryMetaFields) {
                putString("library_meta_fields", next.libraryMetaFields.joinToString(",") { it.name })
            }
            if (next.librarySmartFolders != old.librarySmartFolders) {
                putBoolean("library_smart_folders", next.librarySmartFolders)
            }
        }
    }
}

private fun AppSettings.normalized(): AppSettings = copy(
    readerFontSizeSp = readerFontSizeSp.coerceIn(READER_FONT_SIZE_MIN_SP, READER_FONT_SIZE_MAX_SP),
    readerLineHeight = readerLineHeight.coerceIn(READER_LINE_HEIGHT_MIN, READER_LINE_HEIGHT_MAX),
    readerPageMarginDp = readerPageMarginDp.coerceIn(READER_PAGE_MARGIN_MIN, READER_PAGE_MARGIN_MAX),
    readerProgressLabelSizeSp = readerProgressLabelSizeSp
        .coerceIn(READER_PROGRESS_LABEL_SIZE_MIN_SP, READER_PROGRESS_LABEL_SIZE_MAX_SP),
    readerPageIndicatorSizeSp = readerPageIndicatorSizeSp
        .coerceIn(READER_PAGE_INDICATOR_SIZE_MIN_SP, READER_PAGE_INDICATOR_SIZE_MAX_SP),
    libraryMetaTextSizeSp = libraryMetaTextSizeSp.coerceIn(LIBRARY_META_TEXT_MIN_SP, LIBRARY_META_TEXT_MAX_SP),
)

private fun parseMetaFields(raw: String?): Set<LibraryMetaField> {
    if (raw == null) return DEFAULT_LIBRARY_META_FIELDS
    if (raw.isBlank()) return emptySet()
    val parsed = raw.split(',').mapNotNull { name ->
        runCatching { LibraryMetaField.valueOf(name.trim()) }.getOrNull()
    }.toSet()
    return parsed.ifEmpty { emptySet() }
}

private inline fun <reified T : Enum<T>> android.content.SharedPreferences.enum(key: String, fallback: T): T =
    runCatching { enumValueOf<T>(getString(key, fallback.name) ?: fallback.name) }.getOrDefault(fallback)
