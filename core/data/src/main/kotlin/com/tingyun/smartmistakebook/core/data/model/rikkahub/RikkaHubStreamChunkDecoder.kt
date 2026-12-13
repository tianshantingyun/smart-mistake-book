/*
 * Derived from RikkaHub (https://github.com/rikkahub/rikkahub), AGPL-3.0.
 * Source: ai/src/main/java/me/rerere/ai/provider/stream/StreamChunkDecoder.kt
 * Commit: 077924ae2cb4057fb8821e741bf5beb6970af5de
 * See LICENSE and NOTICE at the repository root.
 */
package com.tingyun.smartmistakebook.core.data.model.rikkahub

/**
 * 一次 Provider 响应流的状态化解码器；每条响应流必须创建独立实例。
 *
 * 这里把 RikkaHub 的通用 `StreamChunk` 事件裁剪成当前项目需要的形状：文本、思考、
 * 工具调用增量与终态。工具参数的 fail-closed 校验仍由项目侧的 ToolCallAccumulator 负责。
 */
internal interface RikkaHubStreamChunkDecoder {
    fun accept(event: RikkaHubSseEvent): RikkaHubDecodeResult

    fun onClosed(): RikkaHubDecodeResult
}

internal data class RikkaHubDecodedToolCall(
    val index: Int,
    val id: String,
    val name: String,
    val arguments: String,
)

internal data class RikkaHubDecodeResult(
    val content: String = "",
    val reasoning: String = "",
    val toolCalls: List<RikkaHubDecodedToolCall> = emptyList(),
    val finishReason: String? = null,
    /** Provider 已明确结束（`[DONE]`），传输层可以关闭连接。 */
    val completed: Boolean = false,
)
