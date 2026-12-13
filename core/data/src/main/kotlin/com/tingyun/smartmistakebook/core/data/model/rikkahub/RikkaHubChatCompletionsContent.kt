/*
 * Derived from RikkaHub (https://github.com/rikkahub/rikkahub), AGPL-3.0.
 * Source: ai/src/main/java/me/rerere/ai/provider/providers/openai/ChatCompletionsContent.kt
 * Commit: 077924ae2cb4057fb8821e741bf5beb6970af5de
 * See LICENSE and NOTICE at the repository root.
 */
package com.tingyun.smartmistakebook.core.data.model.rikkahub

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class RikkaHubChatCompletionsContent(
    val text: String,
    val reasoning: String?,
)

/**
 * 解析响应 / delta 里的 content。
 *
 * 一般是字符串；部分提供方（如 Mistral 开启推理时）是块列表，thinking 块的 thinking
 * 字段又是 text 块列表。流式时思考结束的那一帧会同时带收尾的 thinking 块和回答的第一个
 * text 块，所以要遍历所有块。
 */
internal fun parseRikkaHubChatCompletionsContent(content: JsonElement?): RikkaHubChatCompletionsContent {
    content?.let { element ->
        val primitive = element as? JsonPrimitive
        if (primitive != null && primitive.isString) {
            return RikkaHubChatCompletionsContent(primitive.content, null)
        }
    }
    val chunks = content as? JsonArray ?: return RikkaHubChatCompletionsContent("", null)

    val text = StringBuilder()
    val reasoning = StringBuilder()
    chunks.forEach { element ->
        val chunk = element as? JsonObject ?: return@forEach
        when ((chunk["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content) {
            "text" -> text.append(
                (chunk["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty(),
            )
            "thinking" -> (chunk["thinking"] as? JsonArray)?.forEach { inner ->
                val innerChunk = inner as? JsonObject ?: return@forEach
                if ((innerChunk["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content == "text") {
                    reasoning.append(
                        (innerChunk["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty(),
                    )
                }
            }
        }
    }
    return RikkaHubChatCompletionsContent(text.toString(), reasoning.toString().ifEmpty { null })
}
