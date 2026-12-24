package io.nyxchat.android

import kotlinx.serialization.json.*

enum class ModelKind(val label: String) { CHAT("对话"), IMAGE("绘图"), OTHER("其他") }
enum class ReplyFormat(val label: String, val instruction: String) {
    TEXT("纯文本", "回答使用纯文本，不要使用 Markdown 排版。"),
    MARKDOWN("Markdown", "请使用 Markdown 格式排版回答。"),
    JSON("JSON 对象", "最终回答必须是单个有效的 JSON 对象，不要使用代码围栏或在对象外附加任何文字。")
}

private val imageFamily = Regex(
    """(?:^|[-_./ :])(?:image(?:s|gen)?|dall-e|imagen|flux|stable-diffusion|sdxl|seedream|nano[-_ ]?banana|cogview|kolors|recraft|ideogram|midjourney)(?:$|[-_./ :0-9])""",
    RegexOption.IGNORE_CASE
)
private val nonChatFamily = Regex(
    """(?:^|[-_./ :])(?:embed(?:ding)?s?|rerank(?:er)?|bge|e5|moderation|whisper|tts|stt|asr|transcribe|speech|realtime|sora|veo|kling|video|music|suno|text2video|r1-reranker)(?:$|[-_./ :0-9])""",
    RegexOption.IGNORE_CASE
)

fun Model.inferredKind(): ModelKind? {
    if (imageFamily.containsMatchIn(remote.substringAfterLast('/')) ||
        (provider.startsWith(NYX_PREFIX) && imageFamily.containsMatchIn(alias))) return ModelKind.IMAGE
    if (inferredProfile()?.imageOnlyOutput == true) return ModelKind.IMAGE
    return null
}

internal fun Model.chatCandidate(): Boolean {
    val managed = provider.startsWith(NYX_PREFIX)
    if (!managed && kind != null) return kind == ModelKind.CHAT
    return kind != ModelKind.OTHER && kind != ModelKind.IMAGE && inferredKind() == null &&
        !nonChatFamily.containsMatchIn(remote.substringAfterLast('/')) &&
        (!managed || !nonChatFamily.containsMatchIn(alias))
}

internal fun Model.drawingCandidate(): Boolean =
    isDrawing() || (kind == null && !provider.startsWith(NYX_PREFIX) && chatCandidate())

internal fun Model.withNyxCapabilities(upstream: String): Model {
    val source = copy(remote = upstream)
    val profile = ModelRegistry.inspect(upstream)
        ?: ModelRegistry.inspect(remote)
        ?: alias.takeIf { it.isNotBlank() }?.let { ModelRegistry.inspect(it) }
    val detected = when {
        inferredKind() != null || source.inferredKind() != null || profile?.imageOnlyOutput == true -> ModelKind.IMAGE
        !chatCandidate() || !source.chatCandidate() -> ModelKind.OTHER
        else -> ModelKind.CHAT
    }
    return copy(
        kind = detected,
        window = window.takeIf { it > 0 } ?: (profile?.contextLength ?: 0).coerceAtLeast(0),
        autoVision = profile?.vision,
        autoReasoning = profile?.reasoning,
        autoTools = profile?.tools,
        autoAudio = profile?.audio,
        autoVideo = profile?.video,
    )
}

fun Model.isDrawing() = (kind ?: inferredKind()) == ModelKind.IMAGE

internal fun List<Line>.formatted(format: ReplyFormat?): List<Line> {
    if (format == null) return this
    val lastSystem = indexOfLast { it.role == "system" }
    return if (lastSystem < 0) listOf(Line("system", format.instruction)) + this
        else mapIndexed { index, line ->
            if (index == lastSystem) line.copy(text = line.text + "\n" + format.instruction) else line
        }
}

internal fun JsonObject.output(protocol: Protocol, format: ReplyFormat?): JsonObject {
    if (format != ReplyFormat.JSON || protocol == Protocol.CLAUDE) return this
    val type = buildJsonObject { put("type", "json_object") }
    val original = this
    return buildJsonObject {
        original.forEach { (k, v) -> put(k, v) }
        when (protocol) {
            Protocol.CHAT -> put("response_format", type)
            Protocol.RESPONSES, Protocol.CHATGPT -> putJsonObject("text") { put("format", type) }
            Protocol.GEMINI, Protocol.VERTEX -> putJsonObject("generationConfig") {
                original.obj("generationConfig")?.forEach { (key, value) -> put(key, value) }
                put("responseMimeType", "application/json")
            }
            Protocol.CLAUDE -> Unit
        }
    }
}

internal fun checkJsonReply(text: String) {
    if (runCatching { Json.parseToJsonElement(text) }.getOrNull() !is JsonObject)
        throw Problem("模型未返回有效的 JSON 对象，已保留原文。可调整提示词或恢复默认输出格式")
}
