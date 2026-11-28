package moe.gbxin.saltreader.data

import android.content.SharedPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Regression tests for [SettingsRepository]'s read/write key mapping. The point is that a field
 * added to [AppSettings] must be readable again right after it is written: the original bug was
 * `readerImageFullWidth` being persisted by `update()` but never restored by `read()`.
 */
class AppSettingsTest {
    @Test
    fun everySettingSurvivesWriteThenRead() {
        val prefs = FakePreferences()
        val expected = AppSettings(
            themeMode = ThemeMode.DARK,
            dynamicColor = false,
            amoledBlack = true,
            readerMode = ReaderMode.VERTICAL,
            readingDirection = ReadingDirection.RTL,
            readerBackground = ReaderBackground.SEPIA,
            customBackgroundColor = 0xFF112233,
            keepScreenOn = false,
            debugMode = true,
            debugUnlocked = true,
            nativeReader = true,
            readerPageInfo = ReaderPageInfo.HIDDEN,
            volumeKeyPaging = false,
            grayscale = true,
            invertColors = true,
            readerFontSizeSp = 22,
            readerLineHeight = 2.2f,
            readerPageMarginDp = 40,
            readerImageFullWidth = false,
            readerProgressLabelSizeSp = 14,
            readerPageIndicatorSizeSp = 15,
            readerBatteryIndicator = false,
            readerLiveUpdate = true,
            readerFontFamily = ReaderFontFamily.CUSTOM,
            readerCustomFont = ReaderFontRef(ReaderFontSource.DOCUMENT, "content://doc/custom.otf", "Custom"),
            readerFontHei = ReaderFontRef(ReaderFontSource.SYSTEM, "Noto Sans CJK SC", "Noto Sans"),
            readerFontSong = ReaderFontRef(ReaderFontSource.SYSTEM, "Noto Serif CJK SC", "Noto Serif"),
            readerFontMono = ReaderFontRef(ReaderFontSource.SYSTEM, "monospace", "Mono"),
            readerFontFallback1 = ReaderFontRef(ReaderFontSource.SYSTEM, "fallback-1", "F1"),
            readerFontFallback2 = ReaderFontRef(ReaderFontSource.SYSTEM, "fallback-2", "F2"),
            readerFontFallback3 = ReaderFontRef(ReaderFontSource.SYSTEM, "fallback-3", "F3"),
            readerFontDirectoryUri = "content://tree/fonts",
            readerFontDirectoryLabel = "Fonts",
            libraryLayout = LibraryLayout.LIST,
            libraryColumns = 3,
            libraryTitleSizeSp = 18,
            librarySortAscending = true,
            librarySort = LibrarySort.TITLE,
            libraryMetaVisible = false,
            libraryMetaTextSizeSp = 16,
            libraryMetaFields = setOf(LibraryMetaField.FORMAT, LibraryMetaField.LAST_READ),
            librarySmartFolders = false,
        )

        SettingsRepository(prefs).update { expected }
        assertEquals(expected, SettingsRepository(prefs).state.value)
    }

    @Test
    fun readClampsPersistedOutOfRangeValues() {
        val prefs = FakePreferences().apply {
            putRaw("reader_font_size", 100)
            putRaw("reader_progress_label_size", 0)
            putRaw("reader_page_indicator_size", 99)
            putRaw("library_meta_text_size", 99)
        }

        val settings = SettingsRepository(prefs).state.value
        assertEquals(READER_FONT_SIZE_MAX_SP, settings.readerFontSizeSp)
        assertEquals(READER_PROGRESS_LABEL_SIZE_MIN_SP, settings.readerProgressLabelSizeSp)
        assertEquals(READER_PAGE_INDICATOR_SIZE_MAX_SP, settings.readerPageIndicatorSizeSp)
        assertEquals(LIBRARY_META_TEXT_MAX_SP, settings.libraryMetaTextSizeSp)
    }

    @Test
    fun updateClampsOutOfRangeValuesBeforePersisting() {
        val prefs = FakePreferences()
        val repository = SettingsRepository(prefs)
        repository.update {
            it.copy(
                readerFontSizeSp = 99,
                readerProgressLabelSizeSp = 1,
                readerPageIndicatorSizeSp = 99,
            )
        }

        assertEquals(READER_FONT_SIZE_MAX_SP, repository.state.value.readerFontSizeSp)
        assertEquals(READER_PROGRESS_LABEL_SIZE_MIN_SP, repository.state.value.readerProgressLabelSizeSp)
        assertEquals(READER_PAGE_INDICATOR_SIZE_MAX_SP, repository.state.value.readerPageIndicatorSizeSp)
    }

    @Test
    fun imageFullWidthCanBeTurnedOffAndStaysOffAfterRestart() {
        val prefs = FakePreferences()
        SettingsRepository(prefs).update { it.copy(readerImageFullWidth = false) }

        // A fresh repository simulates the next cold start: the value must come back from disk.
        assertFalse(SettingsRepository(prefs).state.value.readerImageFullWidth)
    }
}

/** Minimal in-memory [SharedPreferences] so the settings key mapping is testable on the JVM. */
private class FakePreferences : SharedPreferences {
    private val values = mutableMapOf<String, Any?>()

    fun putRaw(key: String, value: Any?) {
        values[key] = value
    }

    override fun getAll(): MutableMap<String, *> = values.toMutableMap()

    override fun getString(key: String?, defValue: String?): String? =
        values[key] as? String ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<String>)?.toMutableSet() ?: defValues

    override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue

    override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue

    override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue

    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        values[key] as? Boolean ?: defValue

    override fun contains(key: String?): Boolean = values.containsKey(key)

    override fun edit(): SharedPreferences.Editor = FakeEditor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    private inner class FakeEditor : SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        private val removed = mutableSetOf<String>()

        override fun putString(key: String?, value: String?) = put(key, value)

        override fun putStringSet(key: String?, values: MutableSet<String>?) = put(key, values?.toSet())

        override fun putInt(key: String?, value: Int) = put(key, value)

        override fun putLong(key: String?, value: Long) = put(key, value)

        override fun putFloat(key: String?, value: Float) = put(key, value)

        override fun putBoolean(key: String?, value: Boolean) = put(key, value)

        override fun remove(key: String?): SharedPreferences.Editor = apply {
            pending.remove(key)
            removed.add(key!!)
        }

        override fun clear(): SharedPreferences.Editor = apply {
            pending.clear()
            values.keys.toList().forEach { removed.add(it) }
        }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            removed.forEach { values.remove(it) }
            values.putAll(pending)
        }

        private fun put(key: String?, value: Any?): SharedPreferences.Editor = apply {
            pending[key!!] = value
            removed.remove(key)
        }
    }
}
