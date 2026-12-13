package com.tingyun.smartmistakebook.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-12: free-form tutor text is no longer cut at 8,000 characters by the
 * inline renderer. The old `take(MAX_TEXT_CHARS)` silently dropped the tail and
 * made a completed answer look truncated on screen.
 */
class SafeInlineMarkdownTest {

    @Test
    fun `parse keeps text beyond eight thousand characters`() {
        val text = "a".repeat(12_000) + "TAIL"

        val tokens = SafeInlineMarkdown.parse(text)
        val rendered = tokens.filterIsInstance<InlineToken.Text>()
            .joinToString(separator = "") { it.value }

        assertEquals(text.length, rendered.length)
        assertTrue(rendered.endsWith("TAIL"))
    }

    @Test
    fun `literal keeps text beyond eight thousand characters`() {
        val text = "a".repeat(12_000) + "TAIL"

        val literal = SafeInlineMarkdown.literal(text)

        assertEquals(text.length, literal.length)
        assertTrue(literal.endsWith("TAIL"))
    }
}
