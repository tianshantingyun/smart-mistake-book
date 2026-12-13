/*
 * Derived from RikkaHub (https://github.com/rikkahub/rikkahub), AGPL-3.0.
 * Source: ai/src/main/java/me/rerere/ai/provider/stream/SseEvent.kt
 * Commit: 077924ae2cb4057fb8821e741bf5beb6970af5de
 * See LICENSE and NOTICE at the repository root.
 */
package com.tingyun.smartmistakebook.core.data.model.rikkahub

import kotlinx.serialization.Serializable

/**
 * 与具体 HTTP 客户端无关的 Server-Sent Event。
 *
 * [event] 对应 SSE 的 `event` 字段；Provider 响应 JSON 中的 `type` 仍保留在 [data] 内。
 */
@Serializable
internal data class RikkaHubSseEvent(
    val id: String? = null,
    val event: String? = null,
    val data: String,
    val retryMillis: Long? = null,
)
