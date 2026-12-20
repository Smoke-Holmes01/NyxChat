package io.nyxchat.android

import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.Request

enum class Protocol(val label: String, val base: String, val path: String) {
    CHAT("Chat Completions", "https://api.openai.com/v1", "chat/completions"),
    RESPONSES("OpenAI Responses", "https://api.openai.com/v1", "responses"),
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta", "models"),
    VERTEX("Google Vertex AI", "", "models"),
    CHATGPT("ChatGPT", "https://api.openai.com/v1", "responses"),
    CLAUDE("Claude Messages", "https://api.anthropic.com/v1", "messages"),
}

internal val Protocol.responsesFormat get() = this == Protocol.RESPONSES || this == Protocol.CHATGPT
internal val Protocol.localAccount get() = this == Protocol.VERTEX || this == Protocol.CHATGPT
internal val Protocol.geminiFormat get() = this == Protocol.GEMINI || this == Protocol.VERTEX

fun Provider.switchTo(next: Protocol): Provider {
    if (protocol == next) return this
    if (next.localAccount || protocol.localAccount)
        return Provider(id = id, name = name, enabled = enabled, protocol = next, base = next.base, chatPath = next.path)
    return copy(protocol = next, cacheTtl = null,
        base = if (base == protocol.base) next.base else base, chatPath = next.path)
}

fun Provider.validateProtocol() {
    if (protocol == Protocol.CHATGPT && this != Provider(id = id, name = name, enabled = enabled).switchTo(protocol))
        throw Problem("ChatGPT 只允许使用官方地址和账号授权")
    if (protocol == Protocol.VERTEX) vertexLocation()
    if (cacheTtl != null && (protocol != Protocol.CLAUDE || cacheTtl !in listOf("5m", "1h")))
        throw Problem("请检查提示缓存时长")
}

fun Provider.checkKeyReuse(saved: Provider?, hasNewKey: Boolean, clear: Boolean) {
    if (protocol == Protocol.VERTEX) {
        if (hasNewKey) throw Problem("请通过文件导入服务账号")
        return
    }
    if (saved != null && saved.protocol == Protocol.VERTEX && !clear && !hasNewKey && saved.encryptedKey.isNotEmpty())
        throw Problem("请为新协议填写 API 密钥")
    if (saved != null && base != saved.base && !clear && !hasNewKey && saved.encryptedKey.isNotEmpty())
        throw Problem("地址已变更，请重新填写密钥或清除原密钥")
}

internal fun Provider.authorize(url: HttpUrl, key: String): Request.Builder =
    Request.Builder().url(url).apply {
        if (protocol == Protocol.CHATGPT) throw Problem("请使用 ChatGPT 授权")
        if (protocol == Protocol.VERTEX) throw Problem("Vertex AI 需要服务账号认证")
        if (sealedHeaders != null) providerHeaders(headersText()).forEach { (name, value) -> header(name, value) }
        if (protocol == Protocol.CLAUDE) header("anthropic-version", "2023-06-01")
        if (key.isNotBlank()) when (protocol) {
            Protocol.CLAUDE -> header("x-api-key", key)
            Protocol.GEMINI -> header("x-goog-api-key", key)
            Protocol.RESPONSES -> if (url.host.endsWith(".openai.azure.com") && url.encodedPath.startsWith("/openai/v1/"))
                header("api-key", key) else header("Authorization", "Bearer $key")
            else -> header("Authorization", "Bearer $key")
        }
    }

internal fun Provider.chatUrl(remote: String, stream: Boolean): HttpUrl {
    val url = endpoint(this, chatPath)
    if (!protocol.geminiFormat) return url
    val id = remote.removePrefix("models/")
    if (!id.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9._-]*"))) throw Problem("请填写有效的 Gemini 模型 ID")
    val method = if (stream) "streamGenerateContent" else "generateContent"
    return url.newBuilder().addPathSegment("$id:$method").apply {
        if (stream) addQueryParameter("alt", "sse")
    }.build()
}

internal data class ModelPage(val models: List<Remote>, val next: String? = null)

internal fun Protocol.modelPage(body: String): ModelPage {
    if (this == Protocol.CHAT || this == Protocol.RESPONSES) return ModelPage(parseModels(body))
    val root = Json.parseToJsonElement(body).jsonObject
    if (this == Protocol.CLAUDE) {
        val next = if (root.string("has_more") == "true") root.string("last_id") else null
        return ModelPage(parseModels(body), next)
    }
    if (this == Protocol.VERTEX) return vertexPage(root)
    if (this == Protocol.CHATGPT) {
        val catalog = root.array("models") ?: throw Problem("ChatGPT 模型列表格式无法识别")
        return ModelPage(catalog.mapNotNull { element ->
            val item = element.jsonObject
            if (item.string("visibility") != "list") return@mapNotNull null
            val id = item.string("slug")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Remote(id, item.string("context_window")?.positiveWindow(), null, null, null,
                displayName = item.string("display_name"))
        })
    }
    val items = root.array("models") ?: throw Problem("模型列表格式无法识别")
    return ModelPage(items.mapNotNull {
        val m = it.jsonObject
        if (m.array("supportedGenerationMethods")?.contains(JsonPrimitive("generateContent")) == false)
            return@mapNotNull null
        val id = m.string("name")?.removePrefix("models/")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        Remote(id, m.string("inputTokenLimit")?.positiveWindow(), null, null, null)
    }, root.string("nextPageToken"))
}

internal fun Provider.encodeChat(model: String, lines: List<Line>, stream: Boolean,
    params: Assistant?, image: (String) -> String): JsonObject {
    validateProtocol()
    if (lines.any { line -> line.media.any { !protocol.accepts(it.mediaKind()) } })
        throw Problem("当前协议不支持此音视频格式")
    if (protocol == Protocol.CHAT) return payload(model, lines, stream, params, image)
    val system = lines.filter { it.role == "system" }.joinToString("\n\n") { it.text }
    val turns = lines.filterNot { it.role == "system" }
    return buildJsonObject {
        if (!protocol.geminiFormat) {
            put("model", model)
            put("stream", stream || protocol == Protocol.CHATGPT)
            params?.temperature?.let { put("temperature", it) }
            params?.topP?.let { put("top_p", it) }
        }
        when (protocol) {
            Protocol.RESPONSES, Protocol.CHATGPT -> {
                put("store", false)
                if (system.isNotBlank()) put("instructions", system)
                params?.maxTokens?.let { put("max_output_tokens", it) }
                params?.effort?.let { putJsonObject("reasoning") { put("effort", it) } }
                putJsonArray("input") {
                    for (line in turns) addJsonObject {
                        put("role", line.role)
                        if (line.images.isEmpty()) put("content", line.text) else putJsonArray("content") {
                            if (line.text.isNotEmpty()) addJsonObject {
                                put("type", "input_text")
                                put("text", line.text)
                            }
                            for (file in line.images) addJsonObject {
                                put("type", "input_image")
                                put("detail", "auto")
                                put("image_url", "data:image/jpeg;base64," + image(file))
                            }
                        }
                    }
                }
            }
            Protocol.CLAUDE -> {
                if (params?.temperature != null && params.topP != null)
                    throw Problem("Claude 请只设置温度或 top_p 其中一项")
                if ((params?.temperature ?: 0.0) > 1.0) throw Problem("Claude 温度不能超过 1")
                put("max_tokens", params?.maxTokens ?: 4096)
                if (params?.effort != null && protocol.effortMode(model) == EffortMode.CLAUDE_ADAPTIVE) {
                    putJsonObject("thinking") { put("type", "adaptive") }
                    putJsonObject("output_config") { put("effort", params.effort) }
                }
                cacheTtl?.let { putJsonObject("cache_control") {
                    put("type", "ephemeral")
                    put("ttl", it)
                } }
                if (system.isNotBlank()) put("system", system)
                putJsonArray("messages") {
                    for (line in turns) addJsonObject {
                        put("role", line.role)
                        putJsonArray("content") {
                            for (file in line.images) addJsonObject {
                                put("type", "image")
                                putJsonObject("source") {
                                    put("type", "base64")
                                    put("media_type", "image/jpeg")
                                    put("data", image(file))
                                }
                            }
                            if (line.text.isNotEmpty()) addJsonObject {
                                put("type", "text")
                                put("text", line.text)
                            }
                        }
                    }
                }
            }
            Protocol.GEMINI, Protocol.VERTEX -> {
                if (system.isNotBlank()) putJsonObject("systemInstruction") {
                    putJsonArray("parts") { addJsonObject { put("text", system) } }
                }
                putJsonObject("generationConfig") {
                    params?.effort?.let { effort ->
                        when (protocol.effortMode(model)) {
                            EffortMode.GEMINI_BUDGET -> putJsonObject("thinkingConfig") {
                                put("thinkingBudget", thinkingBudget(effort))
                            }
                            EffortMode.GEMINI_LEVEL -> putJsonObject("thinkingConfig") {
                                put("thinkingLevel", effort.uppercase())
                            }
                            else -> Unit
                        }
                    }
                    params?.maxTokens?.let { put("maxOutputTokens", it) }
                    params?.temperature?.let { put("temperature", it) }
                    params?.topP?.let { put("topP", it) }
                }
                putJsonArray("contents") {
                    for (line in turns) addJsonObject {
                        put("role", if (line.role == BOT) "model" else "user")
                        putJsonArray("parts") {
                            if (line.text.isNotEmpty()) addJsonObject { put("text", line.text) }
                            for (file in line.images + line.media) addJsonObject {
                                putJsonObject("inlineData") {
                                    put("mimeType", if (file in line.media) file.mediaKind().mime else "image/jpeg")
                                    put("data", image(file))
                                }
                            }
                        }
                    }
                }
            }
            Protocol.CHAT -> error("handled above")
        }
    }
}
