package io.nyxchat.android

import kotlinx.serialization.json.*

private fun JsonObject.count(key: String) = string(key)?.toLongOrNull()

/** One decoder per call. Some endpoints send cumulative usage in separate events. */
internal class Events(private val protocol: Protocol, private val stream: Boolean) {
    private var input: Long? = null
    private var created = 0L
    private var cached: Long? = null
    private var output: Long? = null
    // Emit any last text before signalling a truncated generation to the queue.
    var interruption: Problem? = null
        private set
    private var sentText = false
    private var sentThought = false

    fun decode(data: String) = decode(Json.parseToJsonElement(data).jsonObject)

    fun decode(root: JsonObject): Pair<Delta, Boolean> {
        if (protocol == Protocol.CHATGPT && (root.string("type") in listOf("response.failed", "error") ||
                root.obj("error") != null || root.obj("response")?.obj("error") != null))
            throw chatGptFailure(0, root.toString())
        if ((root["error"] != null && root["error"] != JsonNull) || root.string("type") == "error") throw failure(0, root.toString())
        val (delta, completed) = when (protocol) {
            Protocol.CHAT -> decodeChat(root)
            Protocol.RESPONSES, Protocol.CHATGPT -> responses(root)
            Protocol.GEMINI, Protocol.VERTEX -> gemini(root)
            Protocol.CLAUDE -> claude(root)
        }
        val sources = protocol.references(root)
        return (if (sources.isEmpty()) delta else delta.copy(sources = sources)) to completed
    }

    private fun responses(root: JsonObject): Pair<Delta, Boolean> {
        if (stream) when (root.string("type")) {
            "response.output_text.delta", "response.refusal.delta" -> {
                val text = root.string("delta").orEmpty()
                if (text.isNotEmpty()) sentText = true
                return Delta(text) to false
            }
            "response.reasoning_summary_text.delta" -> {
                val thought = root.string("delta").orEmpty()
                if (thought.isNotEmpty()) sentThought = true
                return Delta(thought = thought) to false
            }
            "response.failed" -> throw failure(0, root.toString())
            "response.incomplete" -> interruption = Problem("回复未完成，请检查输出上限或模型限制")
            "response.completed" -> Unit
            else -> return Delta() to false
        }
        val result = root.obj("response") ?: root
        if (result.string("status")?.let { it != "completed" } == true)
            interruption = Problem("回复未完成，请检查服务商状态或输出上限")
        val text = StringBuilder()
        val thought = StringBuilder()
        for (item in result.array("output").orEmpty()) {
            if (!sentText) for (part in item.jsonObject.array("content").orEmpty()) {
                val obj = part.jsonObject
                when (obj.string("type")) {
                    "output_text" -> text.append(obj.string("text").orEmpty())
                    "refusal" -> text.append(obj.string("refusal").orEmpty())
                }
            }
            if (!sentThought) for (part in item.jsonObject.array("summary").orEmpty())
                thought.append(part.jsonObject.string("text").orEmpty())
        }
        val usage = result.obj("usage")
        return Delta(text.toString(), usage?.count("total_tokens"), usage?.count("input_tokens"),
            usage?.count("output_tokens"), usage?.obj("input_tokens_details")?.count("cached_tokens"),
            thought.toString()) to true
    }

    private fun gemini(root: JsonObject): Pair<Delta, Boolean> {
        if (root.obj("promptFeedback")?.string("blockReason") != null) throw Problem("服务商拒绝了本次输入")
        val candidate = root.array("candidates")?.firstOrNull()?.jsonObject
        val reason = candidate?.string("finishReason")
        if (reason != null && reason != "STOP" && reason != "FINISH_REASON_UNSPECIFIED")
            interruption = Problem(if (reason == "MAX_TOKENS") "已达到输出上限，回复不完整" else "服务商中止了生成")
        val text = StringBuilder()
        val thought = StringBuilder()
        for (part in candidate?.obj("content")?.array("parts").orEmpty()) {
            val obj = part.jsonObject
            val target = if (obj.string("thought") == "true") thought else text
            target.append(obj.string("text").orEmpty())
        }
        val usage = root.obj("usageMetadata")
        val generated = usage?.count("candidatesTokenCount")?.plus(usage.count("thoughtsTokenCount") ?: 0)
        return Delta(text.toString(), usage?.count("totalTokenCount"), usage?.count("promptTokenCount"),
            generated, usage?.count("cachedContentTokenCount"), thought.toString()) to (reason == "STOP")
    }

    private fun claude(root: JsonObject): Pair<Delta, Boolean> {
        val type = root.string("type")
        val message = root.obj("message") ?: root
        val usage = message.obj("usage")
        if (usage != null) {
            input = usage.count("input_tokens") ?: input
            created = usage.count("cache_creation_input_tokens") ?: created
            cached = usage.count("cache_read_input_tokens") ?: cached
            output = usage.count("output_tokens") ?: output
        }
        val text = StringBuilder()
        val thought = StringBuilder()
        val blocks = if (stream) listOfNotNull(root.obj("delta"), root.obj("content_block"))
            else message.array("content").orEmpty().map { it.jsonObject }
        for (block in blocks) {
            text.append(block.string("text").orEmpty())
            thought.append(block.string("thinking").orEmpty())
        }
        val prompt = input?.plus(created + (cached ?: 0))
        val total = output?.let { prompt?.plus(it) }
        val stop = root.obj("delta")?.string("stop_reason") ?: message.string("stop_reason")
        if (stop == "max_tokens" || stop == "model_context_window_exceeded")
            interruption = Problem("已达到输出或上下文上限，回复不完整")
        if (stop == "pause_turn") interruption = Problem("模型暂停了工具调用，回复尚未完成")
        val done = !stream || type == "message_stop"
        val delta = if (usage != null || done)
            Delta(text.toString(), total, prompt, output, cached, thought.toString())
        else Delta(text.toString(), thought = thought.toString())
        return delta to done
    }
}
