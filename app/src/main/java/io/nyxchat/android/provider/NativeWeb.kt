package io.nyxchat.android

import kotlinx.serialization.json.*

internal fun JsonObject.withWeb(protocol: Protocol, mode: WebMode?, base: String = protocol.base): JsonObject {
    if (mode?.native != true) return this
    val read = mode == WebMode.URL
    return buildJsonObject {
        for ((key, value) in this@withWeb) put(key, value)
        putJsonArray("tools") {
            addJsonObject {
                when (protocol) {
                    Protocol.RESPONSES, Protocol.CHATGPT -> put("type", "web_search")
                    Protocol.GEMINI, Protocol.VERTEX -> putJsonObject(if (read) "urlContext" else "googleSearch") {}
                    Protocol.CLAUDE -> {
                        put("type", if (read) "web_fetch_20250910" else "web_search_20250305")
                        put("name", if (read) "web_fetch" else "web_search")
                        put("max_uses", if (read) 1 else 3)
                    }
                    Protocol.CHAT -> throw Problem("请切换支持联网的接口协议")
                }
            }
        }
        if (protocol.responsesFormat) {
            put("tool_choice", "required")
            if (base.trimEnd('/') != grok.base) putJsonArray("include") { add("web_search_call.action.sources") }
        }
    }
}

internal fun Protocol.references(root: JsonObject): List<Reference> {
    val result = linkedMapOf<String, Reference>()
    fun add(item: JsonObject?) {
        if (item == null) return
        val ref = reference(item.string("url") ?: item.string("uri") ?: item.string("retrievedUrl"),
            item.string("title"), item.string("cited_text")) ?: return
        result.includeSource(ref)
    }
    fun block(item: JsonObject) {
        item.array("annotations")?.forEach { add(it as? JsonObject) }
        item.array("citations")?.forEach { add(it as? JsonObject) }
        add(item.obj("citation"))
        when (item.string("type")) {
            "web_search_tool_result" -> item.array("content")?.forEach { add(it as? JsonObject) }
            "web_fetch_tool_result" -> add(item.obj("content"))
        }
    }
    when (this) {
        Protocol.RESPONSES, Protocol.CHATGPT -> {
            add(root.obj("annotation"))
            val response = root.obj("response") ?: root
            response.array("citations")?.forEach { value ->
                if (value is JsonPrimitive) add(buildJsonObject { put("url", value) }) else add(value as? JsonObject)
            }
            for (item in response.array("output").orEmpty()) {
                val output = item as? JsonObject ?: continue
                output.array("content")?.forEach { (it as? JsonObject)?.let(::block) }
                output.obj("action")?.array("sources")?.forEach { add(it as? JsonObject) }
            }
        }
        Protocol.GEMINI, Protocol.VERTEX -> {
            val candidate = root.array("candidates")?.firstOrNull()?.jsonObject
            candidate?.obj("groundingMetadata")?.array("groundingChunks")?.forEach { add((it as? JsonObject)?.obj("web")) }
            candidate?.obj("urlContextMetadata")?.array("urlMetadata")?.forEach {
                if (it is JsonObject && it.string("urlRetrievalStatus") == "URL_RETRIEVAL_STATUS_SUCCESS") add(it)
            }
        }
        Protocol.CLAUDE -> {
            root.array("content")?.forEach { block(it.jsonObject) }
            root.obj("delta")?.let(::block)
            root.obj("content_block")?.let(::block)
        }
        Protocol.CHAT -> {
            val choice = root.array("choices")?.firstOrNull()?.jsonObject
            for (item in (choice?.obj("message") ?: choice?.obj("delta"))?.array("annotations").orEmpty()) {
                add((item as? JsonObject)?.obj("url_citation"))
            }
            root.array("citations")?.forEach { value ->
                if (value is JsonPrimitive) add(buildJsonObject { put("url", value) }) else add(value as? JsonObject)
            }
        }
    }
    return result.values.toList()
}
