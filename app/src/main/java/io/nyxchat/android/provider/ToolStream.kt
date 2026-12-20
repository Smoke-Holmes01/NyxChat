package io.nyxchat.android

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import okio.BufferedSource
import java.io.EOFException

private const val MAX_STREAM = 4L * 1024 * 1024
private fun invalid(): Nothing = throw Problem("工具回复不完整或格式异常，已停止本轮调用")

// The preview contains only displayable deltas. No Invocation leaves the decoder
// until a successful terminal event and a complete, validated batch are available.
internal suspend fun BufferedSource.toolStream(protocol: Protocol,
    preview: (suspend (Delta, Boolean) -> Unit)? = null): Decision {
    val decoder = Events(protocol, true)
    val chat = ChatChunks()
    val claude = ClaudeBlocks()
    val gemini = mutableListOf<JsonElement>()
    val text = StringBuilder()
    val thought = StringBuilder()
    val sources = linkedMapOf<String, Reference>()
    var usage = Delta()
    var complete = false
    var parameters = false
    var received = 0L
    val parts = StringBuilder()
    while (true) {
        currentCoroutineContext().ensureActive()
        val eof = exhausted()
        val line = if (eof) "" else try { readUtf8LineStrict(MAX_STREAM) }
            catch (_: EOFException) { invalid() }
        if (line.startsWith("data:")) {
            received += line.toByteArray().size
            if (received > MAX_STREAM) throw Problem("模型返回的工具数据过大")
            parts.appendLine(line.substring(5).trimStart())
        }
        if (line.isNotBlank()) continue
        if (parts.isEmpty()) {
            if (eof) break
            continue
        }
        val data = parts.toString().trim()
        parts.clear()
        if (data == "[DONE]" && protocol == Protocol.CHAT) break
        if (data.isEmpty()) continue
        val root = Json.parseToJsonElement(data).jsonObject
        val (delta, end) = decoder.decode(root)
        val wasReceiving = parameters
        when (protocol) {
            Protocol.CHAT -> {
                val choices = root.array("choices").orEmpty()
                if (choices.size > 1 || complete && choices.isNotEmpty()) invalid()
                choices.singleOrNull()?.let { chat.accept(it.jsonObject) }
                parameters = chat.hasCalls
            }
            Protocol.CLAUDE -> {
                claude.accept(root)
                parameters = claude.hasCalls
            }
            Protocol.GEMINI, Protocol.VERTEX -> {
                val candidates = root.array("candidates").orEmpty()
                if (candidates.size > 1 || complete && candidates.isNotEmpty()) invalid()
                val candidate = candidates.singleOrNull()?.jsonObject
                if (candidate?.string("index")?.let { it != "0" } == true) invalid()
                for (part in candidate?.obj("content")?.array("parts").orEmpty()) {
                    if (part.jsonObject.obj("functionCall") != null) parameters = true
                    gemini.add(part)
                }
            }
            Protocol.RESPONSES, Protocol.CHATGPT -> {
                if (root.string("type") == "response.function_call_arguments.delta" ||
                    root.obj("item")?.string("type") == "function_call") parameters = true
            }
        }
        if (delta.text.isNotEmpty() || delta.thought.isNotEmpty() || delta.sources.isNotEmpty() || parameters != wasReceiving)
            preview?.invoke(delta, parameters)
        decoder.interruption?.let { throw it }
        delta.sources.forEach { sources.includeSource(it) }
        if (protocol.responsesFormat && end) {
            val response = root.obj("response") ?: invalid()
            val final = protocol.decision(response)
            if (parameters && final.calls.isEmpty()) invalid()
            return final.copy(delta = final.delta.copy(sources = sources.values.toList()))
        }
        text.append(delta.text)
        thought.append(delta.thought)
        usage = Delta(tokens = delta.tokens ?: usage.tokens, input = delta.input ?: usage.input,
            output = delta.output ?: usage.output, cached = delta.cached ?: usage.cached)
        if (end) {
            complete = true
            if (protocol == Protocol.CLAUDE) break
        }
    }
    if (!complete) throw Problem("工具回复流意外中断，已保留收到的文字")
    val result = usage.copy(text = text.toString(), thought = thought.toString(), sources = sources.values.toList())
    val root = when (protocol) {
        Protocol.CHAT -> chat.finish(result)
        Protocol.CLAUDE -> claude.finish()
        Protocol.GEMINI, Protocol.VERTEX -> buildJsonObject {
            putJsonArray("candidates") {
                addJsonObject {
                    putJsonObject("content") {
                        put("role", "model")
                        put("parts", JsonArray(gemini))
                    }
                }
            }
        }
        else -> invalid()
    }
    return protocol.decision(root, result)
}

private class ChatChunks {
    private class Call {
        var id: String? = null
        val name = StringBuilder()
        val args = StringBuilder()
        var extra: JsonObject? = null
    }
    private val calls = sortedMapOf<Int, Call>()
    private var reason: String? = null
    val hasCalls get() = calls.isNotEmpty()

    fun accept(choice: JsonObject) {
        if (choice.string("index")?.let { it != "0" } == true) invalid()
        val delta = choice.obj("delta")
        for (item in delta?.array("tool_calls").orEmpty()) {
            val obj = item.jsonObject
            val index = obj.string("index")?.toIntOrNull()?.takeIf { it in 0..7 } ?: invalid()
            if (obj.string("type")?.let { it != "function" } == true) invalid()
            val call = calls.getOrPut(index) { Call() }
            obj.string("id")?.takeIf { it.isNotEmpty() }?.let {
                if (call.id != null && call.id != it || it.length > 512) invalid()
                call.id = it
            }
            obj.obj("extra_content")?.let { call.extra = it }
            val function = obj.obj("function") ?: invalid()
            for (key in listOf("name", "arguments")) {
                val fragment = function[key] ?: continue
                if (fragment == JsonNull) continue
                if (fragment !is JsonPrimitive || !fragment.isString) invalid()
                if (key == "name") call.name.append(fragment.content) else call.args.append(fragment.content)
            }
            if (call.name.length > 128 || call.args.length > 12000) throw Problem("工具调用参数过长")
        }
        reason = choice.string("finish_reason")
    }

    fun finish(result: Delta): JsonObject {
        if (reason != (if (hasCalls) "tool_calls" else "stop")) invalid()
        if (calls.keys.toList() != calls.values.indices.toList()) invalid()
        val msg = buildJsonObject {
            put("role", BOT)
            put("content", result.text)
            if (result.thought.isNotEmpty()) put("reasoning_content", result.thought)
            if (hasCalls) putJsonArray("tool_calls") {
                for (call in calls.values) addJsonObject {
                    put("id", call.id ?: invalid())
                    put("type", "function")
                    call.extra?.let { put("extra_content", it) }
                    putJsonObject("function") {
                        put("name", call.name.toString())
                        put("arguments", call.args.toString())
                    }
                }
            }
        }
        return buildJsonObject { putJsonArray("choices") { addJsonObject { put("message", msg) } } }
    }
}

private class ClaudeBlocks {
    private val blocks = mutableListOf<JsonObject>()
    private var open: JsonObject? = null
    private var reason: String? = null
    private val fields = mutableMapOf<String, StringBuilder>()
    private val citations = mutableListOf<JsonElement>()
    var hasCalls = false
        private set

    fun accept(root: JsonObject) {
        val type = root.string("type")
        if (type == "message_delta") {
            root.obj("delta")?.string("stop_reason")?.let {
                if (open != null || reason != null) invalid()
                reason = it
            }
            return
        }
        if (type !in listOf("content_block_start", "content_block_delta", "content_block_stop")) return
        if (root.string("index")?.toIntOrNull() != blocks.size || reason != null) invalid()
        when (type) {
            "content_block_start" -> {
                if (open != null) invalid()
                open = root.obj("content_block") ?: invalid()
                if (open?.string("type") == "tool_use") hasCalls = true
            }
            "content_block_delta" -> {
                val block = open ?: invalid()
                val change = root.obj("delta") ?: invalid()
                val key = when (change.string("type")) {
                    "text_delta" -> "text"
                    "thinking_delta" -> "thinking"
                    "signature_delta" -> "signature"
                    "input_json_delta" -> "partial_json"
                    "citations_delta" -> {
                        citations += change.obj("citation") ?: invalid()
                        return
                    }
                    else -> invalid()
                }
                val field = fields.getOrPut(key) { StringBuilder(block.string(key).orEmpty()) }
                field.append(change.string(key) ?: invalid())
                if (key == "partial_json" && field.length > 12000) throw Problem("工具调用参数过长")
            }
            "content_block_stop" -> {
                val block = open ?: invalid()
                blocks += buildJsonObject {
                    block.forEach { (k, v) -> put(k, v) }
                    for ((key, value) in fields) {
                        if (key == "partial_json") {
                            if (block.obj("input")?.isNotEmpty() == true) invalid()
                            if (block.string("type") !in setOf("tool_use", "server_tool_use")) invalid()
                            val args = try { Json.parseToJsonElement(value.toString()).jsonObject }
                                catch (_: IllegalArgumentException) { invalid() }
                            put("input", args)
                        } else put(key, value.toString())
                    }
                    if (citations.isNotEmpty()) put("citations", JsonArray(block.array("citations").orEmpty() + citations))
                }
                fields.clear()
                citations.clear()
                open = null
            }
        }
    }

    fun finish(): JsonObject {
        if (open != null || (if (hasCalls) reason != "tool_use" else reason !in setOf("end_turn", "stop_sequence"))) invalid()
        return buildJsonObject { put("content", JsonArray(blocks)) }
    }
}
