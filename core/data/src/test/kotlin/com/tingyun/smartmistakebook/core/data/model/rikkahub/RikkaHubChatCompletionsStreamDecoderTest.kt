package com.tingyun.smartmistakebook.core.data.model.rikkahub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RikkaHubChatCompletionsStreamDecoderTest {

    private fun decoder() = RikkaHubChatCompletionsStreamDecoder()

    @Test
    fun `message fallback is parsed when a proxy sends message instead of delta`() {
        val frame = decoder().accept(
            RikkaHubSseEvent(
                data = """{"choices":[{"message":{"content":"你好"},"finish_reason":"stop"}]}""",
            ),
        )

        assertEquals("你好", frame.content)
        assertEquals("stop", frame.finishReason)
    }

    @Test
    fun `content arrays split thinking blocks into reasoning`() {
        val frame = decoder().accept(
            RikkaHubSseEvent(
                data = """{"choices":[{"delta":{"content":[{"type":"text","text":"答案"},{"type":"thinking","thinking":[{"type":"text","text":"想法"}]}]}}]}""",
            ),
        )

        assertEquals("答案", frame.content)
        assertEquals("想法", frame.reasoning)
    }

    @Test
    fun `tool call fragments accumulate by index and expose the complete arguments`() {
        val decoder = decoder()
        decoder.accept(
            RikkaHubSseEvent(
                data = """{"id":"resp-1","choices":[{"delta":{"tool_calls":[{"index":0,"id":"call-1","type":"function","function":{"name":"LOOKUP","arguments":"{\"a\":"}}]}}]}""",
            ),
        )
        decoder.accept(
            RikkaHubSseEvent(
                data = """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"1}"}}]}}]}""",
            ),
        )
        val frame = decoder.accept(
            RikkaHubSseEvent(data = """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}"""),
        )

        assertEquals(1, frame.toolCalls.size)
        assertEquals("call-1", frame.toolCalls.single().id)
        assertEquals("LOOKUP", frame.toolCalls.single().name)
        assertEquals("""{"a":1}""", frame.toolCalls.single().arguments)
        assertEquals("tool_calls", frame.finishReason)
    }

    @Test
    fun `done marks the stream completed`() {
        val frame = decoder().accept(RikkaHubSseEvent(data = "[DONE]"))

        assertTrue(frame.completed)
    }
}
