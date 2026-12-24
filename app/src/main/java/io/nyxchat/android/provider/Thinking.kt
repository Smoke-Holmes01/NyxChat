package io.nyxchat.android

// Keep model-family detection conservative. A generic "reasoning" flag doesn't tell us
// which native wire parameter a deployment accepts.
internal enum class EffortMode { CHAT, RESPONSES, GEMINI_BUDGET, GEMINI_LEVEL, CLAUDE_ADAPTIVE }

private val geminiBudget = Regex("""gemini-2\.5-(pro|flash(-lite)?)(-\d{3}|-preview(-\d{2}){0,2})?""")
private val geminiLevel = Regex("""gemini-(3(\.[15678])?-flash(-lite)?|3\.1-pro|4-(neon|hydrogen|argon|carbon))(-preview|-\d{3})?""")
private val claudeAdaptive = Regex("""claude-(opus-4-[678]|sonnet-4-6|(opus|sonnet)-5(-5)?|haiku-5-5|(fable|mythos)-5(-[12])?|mythos-preview)(-\d{8})?""")

private fun String.nativeMode(): EffortMode? {
    val id = lowercase().removePrefix("models/").substringAfterLast('/')
    return when {
        geminiBudget.matches(id) -> EffortMode.GEMINI_BUDGET
        geminiLevel.matches(id) -> EffortMode.GEMINI_LEVEL
        claudeAdaptive.matches(id) -> EffortMode.CLAUDE_ADAPTIVE
        else -> null
    }
}

internal fun String.inferredReasoning(): Boolean? {
    val id = lowercase()
    return true.takeIf { nativeMode() != null || id.startsWith("o3") || id.startsWith("o1") ||
        "reasoner" in id || "thinking" in id }
}

internal fun Protocol.effortMode(remote: String): EffortMode? = when (this) {
    Protocol.CHAT -> EffortMode.CHAT
    Protocol.RESPONSES, Protocol.CHATGPT -> EffortMode.RESPONSES
    Protocol.GEMINI, Protocol.VERTEX -> remote.nativeMode()?.takeIf {
        it == EffortMode.GEMINI_BUDGET || it == EffortMode.GEMINI_LEVEL
    }
    Protocol.CLAUDE -> remote.nativeMode()?.takeIf { it == EffortMode.CLAUDE_ADAPTIVE }
}

internal fun thinkingBudget(effort: String) = when (effort) {
    "low" -> 1024
    "medium" -> 4096
    "high" -> 8192
    else -> throw Problem("未知思考强度")
}

internal fun effortHint(provider: Provider?, model: Model?, choice: String?): String {
    if (provider == null || model == null) return "请先选择对话模型。"
    if (!model.supportsEffort()) return "当前模型未确认推理能力，暂不发送强度参数。可在模型设置中确认。"
    val mode = provider.protocol.effortMode(model.remote) ?: return "当前模型没有匹配的思考参数，保持服务商默认设置。"
    if (choice == null || choice == "default") return "使用模型默认设置，不发送思考强度参数。"
    return when (mode) {
        EffortMode.CHAT -> "发送 reasoning_effort = $choice。"
        EffortMode.RESPONSES -> "发送 reasoning.effort = $choice。"
        EffortMode.GEMINI_BUDGET -> "思考预算为 ${thinkingBudget(choice)} Token。思考与正文共用输出上限，请为正文留出空间。"
        EffortMode.GEMINI_LEVEL -> "发送 thinkingLevel = ${choice.uppercase()}。"
        EffortMode.CLAUDE_ADAPTIVE -> "启用自适应思考，发送 output_config.effort = $choice。建议将温度和 top_p 留空。"
    } + " 仅对后续对话生效，可能影响耗时和费用。"
}
