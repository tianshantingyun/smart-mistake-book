/*
 * Derived from RikkaHub (https://github.com/rikkahub/rikkahub), AGPL-3.0.
 * Source: ai/src/main/java/me/rerere/ai/provider/providers/openai/ChatCompletionsStreamDecoder.kt
 * Commit: 077924ae2cb4057fb8821e741bf5beb6970af5de
 * See LICENSE and NOTICE at the repository root.
 *
 * Adapted to this project's model types: text/reasoning/tool-call deltas and the
 * provider terminal state are exposed directly. Image/annotation/reasoning-metadata
 * branches are intentionally not copied because this client does not consume them.
 */
package com.tingyun.smartmistakebook.core.data.model.rikkahub

import com.tingyun.smartmistakebook.core.data.model.InvalidModelResponseException
import java.util.TreeMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

internal class RikkaHubChatCompletionsStreamDecoder : RikkaHubStreamChunkDecoder {
    private val json = Json { ignoreUnknownKeys = true; isLenient = false }
    private val toolCalls = TreeMap<Int, PendingToolCall>()
    private var responseId: String? = null
    private var responseModel: String? = null
    private var finishReason: String? = null
    private var finished = false

    override fun accept(event: RikkaHubSseEvent): RikkaHubDecodeResult {
        if (finished) return RikkaHubDecodeResult(completed = true)
        if (event.data == "[DONE]") {
            finished = true
            return RikkaHubDecodeResult(
                toolCalls = snapshotToolCalls(),
                finishReason = finishReason,
                completed = true,
            )
        }

        val content = StringBuilder()
        val reasoning = StringBuilder()
        event.data.trim().split("\n").filter(String::isNotBlank).forEach { line ->
            // RikkaHub 原版会跳过 `data: null` 之类非对象行；本项目的工具轮要求 fail-closed：
            // 坏帧可能就是丢失的参数片段，静默跳过会让剩余参数看起来仍然完整。这里保留
            // RikkaHub 的解析结构，但把"跳过"改成抛错。
            val payload = try {
                json.parseToJsonElement(line) as? JsonObject
                    ?: throw InvalidModelResponseException("streamed SSE frame is not a JSON object")
            } catch (failure: InvalidModelResponseException) {
                throw failure
            } catch (_: Exception) {
                throw InvalidModelResponseException("streamed SSE frame is not valid JSON")
            }
            payload["error"]?.takeIf { it !is JsonNull }?.let {
                throw InvalidModelResponseException("streamed reply carried an error frame")
            }
            responseId = payload["id"].stringOrNull() ?: responseId
            responseModel = payload["model"].stringOrNull() ?: responseModel

            val choice = (payload["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
            if (choice != null) {
                val message = (choice["delta"] as? JsonObject)
                    ?: (choice["message"] as? JsonObject)
                if (message != null) {
                    val parsed = parseRikkaHubChatCompletionsContent(message["content"])
                    content.append(parsed.text)
                    reasoning.append(parsed.reasoning.orEmpty())
                    message["reasoning_content"].stringOrNull()?.let(reasoning::append)
                    message["reasoning"].stringOrNull()?.let(reasoning::append)
                    message["reasoning_text"].stringOrNull()?.let(reasoning::append)

                    val toolCallDeltas = message["tool_calls"] as? JsonArray
                    if (toolCallDeltas != null && toolCallDeltas.isNotEmpty()) {
                        if (finishReason != null) {
                            throw InvalidModelResponseException(
                                "streamed tool call fragments arrived after the terminal frame",
                            )
                        }
                        toolCallDeltas.forEachIndexed { fallbackIndex, element ->
                            mergeToolCall(element as? JsonObject ?: return@forEachIndexed, fallbackIndex)
                        }
                    }
                }
                choice["finish_reason"].stringOrNull()?.let { reason ->
                    if (finishReason != null && finishReason != reason) {
                        throw InvalidModelResponseException(
                            "streamed reply declared conflicting finish_reason values",
                        )
                    }
                    finishReason = reason
                }
            }
        }
        return RikkaHubDecodeResult(
            content = content.toString(),
            reasoning = reasoning.toString(),
            toolCalls = snapshotToolCalls(),
            finishReason = finishReason,
            completed = false,
        )
    }

    override fun onClosed(): RikkaHubDecodeResult = RikkaHubDecodeResult(
        toolCalls = snapshotToolCalls(),
        finishReason = finishReason,
        completed = true,
    )

    private fun mergeToolCall(chunk: JsonObject, fallbackIndex: Int) {
        val index = (chunk["index"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            ?: fallbackIndex
        val type = chunk["type"].stringOrNull()
        if (type != null && type != FUNCTION_TYPE) {
            throw InvalidModelResponseException("tool call type '$type' is not supported")
        }
        val id = chunk["id"].stringOrNull()?.takeIf(String::isNotBlank)
        val function = chunk["function"] as? JsonObject
        val name = function?.get("name").stringOrNull()?.takeIf(String::isNotBlank)
        val arguments = function?.get("arguments").stringOrNull()

        val call = toolCalls.getOrPut(index) { PendingToolCall() }
        if (id != null) {
            if (call.id != null && call.id != id) {
                throw InvalidModelResponseException("tool call id changed within the same index")
            }
            call.id = id
        }
        if (name != null) {
            if (call.name != null && call.name != name) {
                throw InvalidModelResponseException("tool call name changed within the same index")
            }
            call.name = name
        }
        if (arguments != null) call.arguments.append(arguments)
    }

    private fun snapshotToolCalls(): List<RikkaHubDecodedToolCall> =
        toolCalls.map { (index, call) ->
            RikkaHubDecodedToolCall(
                index = index,
                id = call.id?.takeIf(String::isNotBlank)
                    ?: "${responseId?.takeIf(String::isNotBlank) ?: "response"}:tool-$index",
                name = call.name.orEmpty(),
                arguments = call.arguments.toString(),
            )
        }

    private class PendingToolCall {
        var id: String? = null
        var name: String? = null
        val arguments = StringBuilder()
    }

    private companion object {
        const val FUNCTION_TYPE = "function"
    }
}

private fun kotlinx.serialization.json.JsonElement?.stringOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
