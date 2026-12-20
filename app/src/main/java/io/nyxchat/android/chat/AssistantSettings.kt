package io.nyxchat.android

internal fun Assistant.withEditorValues(
    history: String, temperature: String, topP: String, maximum: String,
): Assistant {
    val count = history.trim().toIntOrNull()?.takeIf { it >= 0 }
        ?: throw Problem("请填写非负整数，只有 0 表示不限制历史条数")
    fun decimal(raw: String, upper: Double, label: String): Double? {
        if (raw.isBlank()) return null
        return raw.trim().toDoubleOrNull()?.takeIf { it in 0.0..upper }
            ?: throw Problem("$label 需要在 0 到 ${upper.toInt()} 之间")
    }
    val tokens = if (maximum.isBlank()) null else maximum.trim().toIntOrNull()?.takeIf { it > 0 }
        ?: throw Problem("最大输出 Token 请填写正整数或留空")
    if (name.isBlank()) throw Problem("请填写名称")
    return copy(name = name.trim(), tag = tag?.trim()?.ifEmpty { null }, limit = count,
        temperature = decimal(temperature, 2.0, "随机性"), topP = decimal(topP, 1.0, "采样范围"), maxTokens = tokens)
}

internal fun assistantTag(a: Assistant): String = a.tag?.takeIf { it.isNotBlank() } ?: when {
    a.name.contains("编程") || a.name.contains("代码") || a.prompt.contains("代码") || a.prompt.contains("审查") -> "编程"
    a.name.contains("写") || a.name.contains("润色") || a.prompt.contains("写作") || a.prompt.contains("文章") -> "写作"
    else -> "日常"
}

internal fun List<Assistant>.findAssistants(query: String, tag: String?): List<Assistant> {
    val term = query.trim()
    return filter { a ->
        (tag == null || assistantTag(a) == tag) &&
            (term.isEmpty() || a.name.contains(term, ignoreCase = true) || a.prompt.contains(term, ignoreCase = true))
    }
}
