package moe.gbxin.saltreader.data

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pure-JVM regression tests for MOBI HTML sanitization in [EpubIndexer]. */
class EpubIndexerTest {

    @Test
    fun `sanitizeMobiHtml strips scripts iframes event handlers and javascript urls`() {
        val raw = """
            <div>
              <h1>Chapter 1</h1>
              <script>alert('xss')</script>
              <iframe src="https://evil.example/frame"></iframe>
              <p onclick="steal()">Hello <a href="javascript:alert(1)">world</a></p>
              <img src="data:image/png;base64,AAAA" onerror="bad()">
            </div>
        """.trimIndent()
        val sanitized = EpubIndexer.sanitizeMobiHtml(raw)
        assertTrue(sanitized.contains("Chapter 1"))
        assertTrue(sanitized.contains("Hello"))
        assertFalse(sanitized.contains("<script", ignoreCase = true))
        assertFalse(sanitized.contains("alert('xss')", ignoreCase = true))
        assertFalse(sanitized.contains("<iframe", ignoreCase = true))
        assertFalse(sanitized.contains("onclick", ignoreCase = true))
        assertFalse(sanitized.contains("onerror", ignoreCase = true))
        assertFalse(sanitized.contains("javascript:", ignoreCase = true))
    }

    @Test
    fun `sanitizeMobiHtml preserves safe paragraph and inline markup`() {
        val raw = "<p>First <strong>bold</strong> and <em>italic</em>.</p><p>Second.</p>"
        val sanitized = EpubIndexer.sanitizeMobiHtml(raw)
        assertTrue(sanitized.contains("First"))
        assertTrue(sanitized.contains("<strong>bold</strong>"))
        assertTrue(sanitized.contains("<em>italic</em>"))
        assertTrue(sanitized.contains("Second."))
    }
}
