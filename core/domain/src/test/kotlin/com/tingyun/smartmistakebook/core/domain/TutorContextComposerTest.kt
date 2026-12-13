package com.tingyun.smartmistakebook.core.domain

import com.tingyun.smartmistakebook.core.model.TutorChatHistoryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-12: the client no longer trades older exchanges for a digest. The whole
 * conversation stays verbatim; only the per-string OOM guard remains on each
 * [TutorChatHistoryEntry].
 */
class TutorContextComposerTest {

    private fun entry(student: String, assistant: String) = TutorChatHistoryEntry(
        studentMessage = student,
        assistantMarkdown = assistant,
    )

    @Test
    fun `a conversation is carried without a digest`() {
        val window = TutorContextComposer.compose(
            listOf(
                entry("第一问：函数单调性怎么判断？", "先求导，再看导数的符号。"),
                entry("第二问：极值点怎么求？", "令导数为零，再判断两侧符号。"),
            ),
        )

        assertEquals(2, window.recent.size)
        assertNull(window.digest)
        assertEquals(0, window.droppedExchanges)
    }

    @Test
    fun `a long conversation keeps every exchange instead of summarizing older ones`() {
        val entries = buildList {
            repeat(30) { index ->
                add(entry("第$index 问：这题怎么做？", "第$index 轮讲解".padEnd(20_000, 'y')))
            }
            add(entry("最后一问：那答案是多少？", "看前面几步连起来。"))
        }

        val window = TutorContextComposer.compose(entries)

        assertEquals(entries.size, window.recent.size)
        assertNull(window.digest)
        assertEquals(0, window.droppedExchanges)
    }

    @Test
    fun `an empty conversation has no digest`() {
        val window = TutorContextComposer.compose(emptyList<TutorChatHistoryEntry>())

        assertTrue(window.recent.isEmpty())
        assertNull(window.digest)
        assertEquals(0, window.droppedExchanges)
    }

    @Test
    fun `a window cannot claim a summary that never happened`() {
        val rejection = runCatching {
            TutorContextWindow(recent = emptyList(), digest = "摘要", droppedExchanges = 0)
        }.exceptionOrNull()

        assertTrue(rejection is IllegalArgumentException)
    }
}
