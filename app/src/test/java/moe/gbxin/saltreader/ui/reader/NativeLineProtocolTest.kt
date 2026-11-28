package moe.gbxin.saltreader.ui.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 固化 Rust 输出协议（11 位样式编码 / 表格 / 图片行）的 JVM 契约测试。 */
class NativeLineProtocolTest {
    private val style = "3818" + "3" + "00" + "00" + "00" // size 3.8, line 1.8, bold+italic

    @Test
    fun decodes_styled_text_line() {
        val line = decodeNativeLine("\u0001" + style + "正文")
        assertEquals("正文", line.text)
        assertEquals(3.8f, line.sizeRatio)
        assertEquals(1.8f, line.lineHeightRatio)
        assertTrue(line.bold)
        assertTrue(line.italic)
        assertFalse(line.mono)
        assertEquals(0, line.align)
        assertEquals(0f, line.gapEm)
    }

    @Test
    fun decodes_table_line() {
        val raw = "\u0002" + "01" + "02" + "4" + "\u0001" + style + "a"
        val line = decodeNativeLine(raw)
        assertEquals("a", line.text)
        assertEquals(1, line.tableCol)
        assertEquals(2, line.tableCols)
        assertFalse(line.tableRowStart)
        assertFalse(line.tableLastRow)
        assertTrue(line.tableRowEnd)
    }

    @Test
    fun decodes_block_image_line() {
        val line = decodeNativeLine("\u0003" + "00004" + "08")
        assertEquals(4, line.imageId)
        assertEquals(0.8f, line.gapEm)
        assertEquals("", line.text)
    }

    @Test
    fun decodes_precise_styled_text_line() {
        // 0.01 precision: size=1.25 (125), line=1.80 (180), flags=4 (mono), align=03, indent=2.00 (200), gap=0.35 (035)
        val line = decodeNativeLine("\u0006" + "125" + "180" + "4" + "03" + "200" + "035" + "code")
        assertEquals("code", line.text)
        assertEquals(1.25f, line.sizeRatio)
        assertEquals(1.80f, line.lineHeightRatio)
        assertFalse(line.bold)
        assertFalse(line.italic)
        assertTrue(line.mono)
        assertEquals(3, line.align)
        assertEquals(0.35f, line.gapEm)
        assertEquals(2.00f, line.leftIndentEm)
    }

    @Test
    fun decodes_precise_block_image_line() {
        val line = decodeNativeLine("\u0007" + "00012" + "075")
        assertEquals(12, line.imageId)
        assertEquals(0.75f, line.gapEm)
        assertEquals("", line.text)
    }
}
