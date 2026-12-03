package com.tingyun.smartmistakebook.core.data.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiSseDoneTerminatorWindowTest {

    private val terminator = "data: [DONE]"

    @Test
    fun detectsTerminatorInTheUnscannedTail() {
        val accumulated = "data: {\"content\":\"reply\"}\n\n$terminator\n\n"
        val cursor = SseFrameCursor()
        assertFalse(cursor.consume(accumulated.substringBefore(terminator)))
        assertTrue(cursor.consume(accumulated))
    }

    @Test
    fun doesNotMisfireOnATerminatorAlreadyScanned() {
        val accumulated = "data: {\"content\":\"reply\"}\n\n$terminator\n\n"
        val cursor = SseFrameCursor()
        assertTrue(cursor.consume(accumulated))
        assertFalse(cursor.consume(accumulated))
    }

    @Test
    fun catchesATerminatorStraddlingTwoChunks() {
        val prefix = "data: {\"content\":\"reply\"}\n\ndata: [D"
        val suffix = "ONE]\n\n"
        val cursor = SseFrameCursor()
        assertFalse(cursor.consume(prefix))
        assertTrue(cursor.consume(prefix + suffix))
    }
}
