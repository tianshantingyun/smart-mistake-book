package com.tingyun.smartmistakebook.core.domain

import com.tingyun.smartmistakebook.core.model.TutorChatHistoryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-12: the client no longer applies a count or aggregate-character window to
 * tutor history. Dropping older exchanges made the model forget its own earlier
 * explanations; the provider/model context window is the only real limit.
 */
class TutorHistoryBudgetTest {

    /** One whole exchange; the first character of each field is the marker. */
    private fun entry(studentChars: Int, assistantChars: Int, marker: String) =
        TutorChatHistoryEntry(
            studentMessage = marker.padEnd(studentChars, 'x'),
            assistantMarkdown = marker.padEnd(assistantChars, 'y'),
        )

    private fun markers(entries: List<TutorChatHistoryEntry>): List<String> =
        entries.map { it.studentMessage.take(1) }

    @Test
    fun `an empty history stays empty`() {
        assertTrue(TutorHistoryBudget.bounded(emptyList()).isEmpty())
    }

    @Test
    fun `every exchange is returned whole in chronological order`() {
        val entries = listOf(entry(10, 10, "a"), entry(10, 10, "b"), entry(10, 10, "c"))

        val bounded = TutorHistoryBudget.bounded(entries)

        assertEquals(listOf("a", "b", "c"), markers(bounded))
    }

    @Test
    fun `more exchanges than the old count window are all retained`() {
        val entries = ('a'..'j').map { letter -> entry(1, 0, letter.toString()) }

        val bounded = TutorHistoryBudget.bounded(entries)

        assertEquals(entries.size, bounded.size)
        assertEquals(listOf("a", "b", "c", "d", "e", "f", "g", "h", "i", "j"), markers(bounded))
    }

    @Test
    fun `a large conversation is not trimmed by an aggregate character budget`() {
        // 每轮 10k 字符，40 轮 = 400k；旧 24k 预算会砍到只剩最近两轮。
        val entries = (1..40).map { index ->
            entry(5_000, 5_000, index.toString().takeLast(1))
        }

        val bounded = TutorHistoryBudget.bounded(entries)

        assertEquals(40, bounded.size)
    }
}
