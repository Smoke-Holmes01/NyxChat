package io.nyxchat.android

import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

private sealed interface TokenSpec {
    fun matches(token: String): Boolean
}

private data class TokenAlternatives(val options: Set<String>) : TokenSpec {
    override fun matches(token: String): Boolean = options.contains(token)
}

private data class TokenRegex(val regex: Regex) : TokenSpec {
    override fun matches(token: String): Boolean = regex.matches(token)
}

private interface TokenMatcher {
    fun score(modelId: String, tokens: List<String>): Int?
}

private object MatchNone : TokenMatcher {
    override fun score(modelId: String, tokens: List<String>): Int? = null
}

private class AndMatcher(
    private val matchers: List<TokenMatcher>,
) : TokenMatcher {
    override fun score(modelId: String, tokens: List<String>): Int? {
        var total = 0
        for (matcher in matchers) {
            val score = matcher.score(modelId, tokens) ?: return null
            total += score
        }
        return total
    }
}

private class ExactIdMatcher(
    private val id: String,
) : TokenMatcher {
    override fun score(modelId: String, tokens: List<String>): Int? {
        return if (modelId.equals(id, ignoreCase = true)) {
            EXACT_ID_BONUS + tokens.size
        } else {
            null
        }
    }
}

private class TokenSequenceMatcher(
    private val specs: List<TokenSpec>,
) : TokenMatcher {
    override fun score(modelId: String, tokens: List<String>): Int? {
        if (specs.isEmpty()) return null
        var specIndex = 0
        for ((index, token) in tokens.withIndex()) {
            if (isMagnitude(tokens, index)) continue
            if (specs[specIndex].matches(token)) {
                specIndex += 1
                if (specIndex == specs.size) return specs.size
            }
        }
        return null
    }
}

private class NotTokenSequenceMatcher(
    private val specs: List<TokenSpec>,
) : TokenMatcher {
    private val matcher = TokenSequenceMatcher(specs)

    override fun score(modelId: String, tokens: List<String>): Int? {
        return if (matcher.score(modelId, tokens) == null) 0 else null
    }
}

private const val EXACT_ID_BONUS = 1000
private val MAGNITUDE_SUFFIXES = setOf("b", "k")

private fun isMagnitude(tokens: List<String>, index: Int): Boolean =
    tokens[index].first().isDigit() && tokens.getOrNull(index + 1) in MAGNITUDE_SUFFIXES

private fun parseTokenSpec(spec: String): TokenSpec {
    val options = spec.split('|')
        .map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }
        .toSet()
    return TokenAlternatives(options)
}

internal fun tokenizeModelId(modelId: String): List<String> {
    val tokens = mutableListOf<String>()
    val input = modelId.lowercase()
    var index = 0
    while (index < input.length) {
        val ch = input[index]
        when {
            ch.isLetter() -> {
                val start = index
                index += 1
                while (index < input.length && input[index].isLetter()) {
                    index += 1
                }
                tokens.add(input.substring(start, index))
            }
            ch.isDigit() -> {
                val start = index
                index += 1
                while (index < input.length && input[index].isDigit()) {
                    index += 1
                }
                tokens.add(input.substring(start, index))
            }
            else -> {
                tokens.add(ch.toString())
                index += 1
            }
        }
    }
    return tokens
}

private class ModelDefinition(
    private val matcher: TokenMatcher,
    val vision: Boolean,
    val imageOutput: Boolean,
    val audio: Boolean,
    val video: Boolean,
    val tools: Boolean,
    val reasoning: Boolean,
    val contextLength: Int? = null,
) {
    fun matchScore(modelId: String, tokens: List<String>): Int? =
        matcher.score(modelId, tokens)
}

private class ModelDefinitionBuilder {
    private val matchers = mutableListOf<TokenMatcher>()
    private var vision = false
    private var imageOutput = false
    private var audio = false
    private var video = false
    private var tools = false
    private var reasoning = false
    private var contextLength: Int? = null

    fun tokens(vararg specs: String) {
        matchers += TokenSequenceMatcher(specs.map(::parseTokenSpec))
    }

    fun tokens(vararg specs: TokenSpec) {
        matchers += TokenSequenceMatcher(specs.toList())
    }

    fun notTokens(vararg specs: String) {
        matchers += NotTokenSequenceMatcher(specs.map(::parseTokenSpec))
    }

    fun exact(id: String) {
        matchers += ExactIdMatcher(id)
    }

    fun visionInput() {
        vision = true
    }

    fun imageOutput() {
        imageOutput = true
    }

    fun audioInput() {
        audio = true
    }

    fun videoInput() {
        video = true
    }

    fun toolAbility() {
        tools = true
    }

    fun reasoningAbility() {
        reasoning = true
    }

    fun toolReasoningAbility() {
        tools = true
        reasoning = true
    }

    fun contextLength(tokens: Int) {
        contextLength = tokens
    }

    fun build(): ModelDefinition {
        val matcher = when {
            matchers.isEmpty() -> MatchNone
            matchers.size == 1 -> matchers.first()
            else -> AndMatcher(matchers.toList())
        }
        return ModelDefinition(
            matcher = matcher,
            vision = vision,
            imageOutput = imageOutput,
            audio = audio,
            video = video,
            tools = tools,
            reasoning = reasoning,
            contextLength = contextLength,
        )
    }
}

private fun defineModel(block: ModelDefinitionBuilder.() -> Unit): ModelDefinition =
    ModelDefinitionBuilder().apply(block).build()

private fun tokenRegex(pattern: String): TokenSpec =
    TokenRegex(pattern.toRegex(RegexOption.IGNORE_CASE))

internal object ModelRegistry {
    private val Int.k: Int get() = this * 1_000
    private val Int.m: Int get() = this * 1_000_000

    private val GPT_3_5 = defineModel {
        tokens("gpt", "3", "5")
        toolAbility()
    }

    private val GPT4O = defineModel {
        tokens("gpt", "4", "o")
        visionInput()
        toolAbility()
    }

    private val GPT_4O_AUDIO = defineModel {
        tokens("gpt", "4", "o", "audio")
        audioInput()
        toolAbility()
    }

    private val GPT_AUDIO = defineModel {
        tokens("gpt", "audio")
        audioInput()
        toolAbility()
    }

    private val GPT_4_1 = defineModel {
        tokens("gpt", "4", "1")
        visionInput()
        toolAbility()
    }

    private val OPENAI_O_MODELS = defineModel {
        tokens(tokenRegex("^o$"), tokenRegex("^\\d+$"))
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_OSS = defineModel {
        tokens("gpt", "oss")
        toolReasoningAbility()
    }

    private val GPT_5 = defineModel {
        tokens("gpt", "5")
        notTokens("gpt", "5", ".")
        notTokens("gpt", "5", "chat")
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_5_1 = defineModel {
        tokens("gpt", "5", "1")
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_5_2 = defineModel {
        tokens("gpt", "5", "2")
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_5_3 = defineModel {
        tokens("gpt", "5", "3")
        visionInput()
        toolAbility()
    }

    private val GPT_5_4 = defineModel {
        tokens("gpt", "5", "4")
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_5_4_MINI = defineModel {
        tokens("gpt", "5", "4", "mini")
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_5_4_NANO = defineModel {
        tokens("gpt", "5", "4", "nano")
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_5_5 = defineModel {
        tokens("gpt", "5", "5")
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_5_6 = defineModel {
        tokens("gpt", "5", "6")
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_6 = defineModel {
        tokens("gpt", "6")
        visionInput()
        toolReasoningAbility()
    }

    private val GEMINI_20_FLASH = defineModel {
        tokens("gemini", "2", "0", "flash")
        visionInput()
        audioInput()
        videoInput()
        toolAbility()
    }

    private val GEMINI_2_5_FLASH = defineModel {
        tokens("gemini", "2", "5", "flash")
        notTokens("image")
        visionInput()
        audioInput()
        videoInput()
        toolReasoningAbility()
    }

    private val GEMINI_2_5_PRO = defineModel {
        tokens("gemini", "2", "5", "pro")
        visionInput()
        audioInput()
        videoInput()
        toolReasoningAbility()
    }

    private val GEMINI_2_5_IMAGE = defineModel {
        tokens("gemini", "2", "5", "flash", "image")
        visionInput()
        imageOutput()
    }

    private val GEMINI_3_PRO_IMAGE = defineModel {
        tokens("gemini", "3", "pro", "image")
        visionInput()
        imageOutput()
    }

    private val GEMINI_NANO_BANANA = defineModel {
        tokens("nano", "banana")
        visionInput()
        imageOutput()
    }

    private val GEMINI_3_PRO = defineModel {
        tokens("gemini", "3", "pro")
        visionInput()
        audioInput()
        videoInput()
        toolReasoningAbility()
    }

    private val GEMINI_3_FLASH = defineModel {
        tokens("gemini", "3", "flash")
        visionInput()
        audioInput()
        videoInput()
        toolReasoningAbility()
    }

    private val GEMINI_3_1_PRO_PREVIEW = defineModel {
        tokens("gemini", "3", "1", "pro", "preview")
        visionInput()
        audioInput()
        videoInput()
        toolReasoningAbility()
    }

    private val GEMINI_3_1_PRO_PREVIEW_CUSTOMTOOLS = defineModel {
        tokens("gemini", "3", "1", "pro", "preview", "customtools")
        visionInput()
        audioInput()
        videoInput()
        toolReasoningAbility()
    }

    private val GEMINI_3_1_FLASH_IMAGE = defineModel {
        tokens("gemini", "3", "1", "flash", "image")
        visionInput()
        imageOutput()
        reasoningAbility()
    }

    private val GEMINI_3_5 = defineModel {
        tokens("gemini", "3", "5")
        visionInput()
        audioInput()
        videoInput()
        toolReasoningAbility()
    }

    private val GEMINI_4 = defineModel {
        tokens("gemini", "4")
        visionInput()
        audioInput()
        videoInput()
        toolReasoningAbility()
    }

    private val GEMINI_FLASH_LATEST = defineModel {
        exact("gemini-flash-latest")
        visionInput()
        audioInput()
        videoInput()
        toolReasoningAbility()
    }

    private val GEMINI_PRO_LATEST = defineModel {
        exact("gemini-pro-latest")
        visionInput()
        audioInput()
        videoInput()
        toolReasoningAbility()
    }

    private val CLAUDE_3 = defineModel {
        tokens("claude", "3")
        notTokens("claude", "4")
        notTokens("claude", "5")
        visionInput()
        toolAbility()
    }

    private val CLAUDE_4 = defineModel {
        tokens("claude", "4")
        visionInput()
        toolReasoningAbility()
    }

    private val CLAUDE_4_5 = defineModel {
        tokens("claude", "4", "5")
        visionInput()
        toolReasoningAbility()
    }

    private val CLAUDE_SONNET_4_6 = defineModel {
        tokens("claude", "sonnet", "4", "6")
        visionInput()
        toolReasoningAbility()
    }

    private val CLAUDE_OPUS_4_6 = defineModel {
        tokens("claude", "opus", "4", "6")
        visionInput()
        toolReasoningAbility()
    }

    private val CLAUDE_OPUS_4_7 = defineModel {
        tokens("claude", "opus", "4", "7")
        visionInput()
        toolReasoningAbility()
    }

    private val CLAUDE_OPUS_4_8 = defineModel {
        tokens("claude", "opus", "4", "8")
        visionInput()
        toolReasoningAbility()
    }

    private val CLAUDE_SONNET_5 = defineModel {
        tokens("claude", "sonnet", "5")
        notTokens("claude", "sonnet", "4")
        visionInput()
        toolReasoningAbility()
        contextLength(1.m)
    }

    private val CLAUDE_OPUS_5 = defineModel {
        tokens("claude", "opus", "5")
        notTokens("claude", "opus", "4")
        visionInput()
        toolReasoningAbility()
        contextLength(1.m)
    }

    private val CLAUDE_SONNET_5_5 = defineModel {
        tokens("claude", "sonnet", "5", "5")
        notTokens("claude", "sonnet", "4")
        visionInput()
        toolReasoningAbility()
        contextLength(1.m)
    }

    private val CLAUDE_OPUS_5_5 = defineModel {
        tokens("claude", "opus", "5", "5")
        notTokens("claude", "opus", "4")
        visionInput()
        toolReasoningAbility()
        contextLength(1.m)
    }

    private val DEEPSEEK_V3_MODEL = defineModel {
        tokens("deepseek", "v", "3")
        toolAbility()
    }

    private val DEEPSEEK_CHAT = defineModel {
        tokens("deepseek", "chat")
        toolAbility()
    }

    private val DEEPSEEK_R1_MODEL = defineModel {
        tokens("deepseek", "r", "1")
        toolReasoningAbility()
    }

    private val DEEPSEEK_REASONER = defineModel {
        tokens("deepseek", "reasoner")
        toolReasoningAbility()
    }

    private val DEEPSEEK_FLASH = defineModel {
        tokens("deepseek", "flash")
        visionInput()
        toolReasoningAbility()
    }

    private val DEEPSEEK_V4_FLASH = defineModel {
        tokens("deepseek", "v", "4", "flash")
        toolReasoningAbility()
        contextLength(1.m)
    }

    private val DEEPSEEK_V4_FLASH_VISION_EXP = defineModel {
        tokens("deepseek", "v", "4", "flash", "vision", "exp")
        visionInput()
        toolReasoningAbility()
        contextLength(1.m)
    }

    private val DEEPSEEK_V4_1_FLASH = defineModel {
        tokens("deepseek", "v", "4", "1", "flash")
        visionInput()
        toolReasoningAbility()
        contextLength(1.m)
    }

    private val DEEPSEEK_V4_PRO = defineModel {
        tokens("deepseek", "v", "4", "pro")
        toolReasoningAbility()
        contextLength(1.m)
    }

    private val DEEPSEEK_V3_1 = defineModel {
        tokens("deepseek", "v", "3", "1")
        toolReasoningAbility()
    }

    private val DEEPSEEK_V3_2 = defineModel {
        tokens("deepseek", "v", "3", "2")
        toolReasoningAbility()
    }

    private val QWEN_VL = defineModel {
        tokens("qwen", "vl")
        visionInput()
        toolAbility()
    }

    private val QWEN_2_5_VL = defineModel {
        tokens("qwen", "2", "5", "vl")
        visionInput()
        toolAbility()
    }

    private val QWEN_3 = defineModel {
        tokens("qwen", "3")
        toolReasoningAbility()
    }

    private val QWEN_3_VL = defineModel {
        tokens("qwen", "3", "vl")
        visionInput()
        toolReasoningAbility()
    }

    private val QWEN_3_5 = defineModel {
        tokens("qwen", "3", "5")
        visionInput()
        toolReasoningAbility()
    }

    private val QWEN_3_6 = defineModel {
        tokens("qwen", "3", "6")
        visionInput()
        toolReasoningAbility()
    }

    private val QWEN_3_7 = defineModel {
        tokens("qwen", "3", "7")
        visionInput()
        toolReasoningAbility()
    }

    private val QWEN_3_8 = defineModel {
        tokens("qwen", "3", "8")
        visionInput()
        toolReasoningAbility()
    }

    private val QWEN_3_5_MAX = defineModel {
        tokens("qwen", "3", "5", "max")
        toolReasoningAbility()
    }

    private val QWEN_3_6_MAX = defineModel {
        tokens("qwen", "3", "6", "max")
        toolReasoningAbility()
    }

    private val QWEN_3_7_MAX = defineModel {
        tokens("qwen", "3", "7", "max")
        toolReasoningAbility()
    }

    private val QWEN_3_8_MAX = defineModel {
        tokens("qwen", "3", "8", "max")
        toolReasoningAbility()
    }

    private val DOUBAO_1_6 = defineModel {
        tokens("doubao", "1", "6")
        visionInput()
        toolReasoningAbility()
    }

    private val DOUBAO_1_8 = defineModel {
        tokens("doubao", "1", "8")
        visionInput()
        toolReasoningAbility()
    }

    private val DOUBAO_2_0 = defineModel {
        tokens("doubao", "2", "0")
        visionInput()
        toolReasoningAbility()
    }

    private val DOUBAO_2_1 = defineModel {
        tokens("doubao", "2", "1")
        visionInput()
        toolReasoningAbility()
    }

    private val GROK_4 = defineModel {
        tokens("grok", "4")
        visionInput()
        toolReasoningAbility()
    }

    private val KIMI_K2 = defineModel {
        tokens("kimi", "k", "2")
        toolReasoningAbility()
    }

    private val KIMI_K2_5 = defineModel {
        tokens("kimi", "k", "2", "5")
        visionInput()
        toolReasoningAbility()
    }

    private val KIMI_K2_6 = defineModel {
        tokens("kimi", "k", "2", "6")
        visionInput()
        toolReasoningAbility()
    }

    private val KIMI_K3 = defineModel {
        tokens("kimi", "k", "3")
        visionInput()
        toolReasoningAbility()
    }

    private val KIMI_K3_ALIAS = defineModel {
        exact("k3")
        visionInput()
        toolReasoningAbility()
    }

    private val STEP_3 = defineModel {
        tokens("step", "3")
        visionInput()
        toolReasoningAbility()
    }

    private val STEP_3_7_FLASH = defineModel {
        tokens("step", "3", "7", "flash")
        visionInput()
        toolReasoningAbility()
    }

    private val STEP_5 = defineModel {
        tokens("step", "5")
        visionInput()
        toolReasoningAbility()
    }

    private val INTERN_S1 = defineModel {
        tokens("intern", "s", "1")
        visionInput()
        toolReasoningAbility()
    }

    private val GLM_4V = defineModel {
        tokens("glm", "4", "v")
        visionInput()
        toolAbility()
    }

    private val GLM_4_6V = defineModel {
        tokens("glm", "4", "6", "v")
        visionInput()
        toolAbility()
    }

    private val GLM_4_5 = defineModel {
        tokens("glm", "4", "5")
        toolReasoningAbility()
    }

    private val GLM_4_6 = defineModel {
        tokens("glm", "4", "6")
        toolReasoningAbility()
    }

    private val GLM_4_7 = defineModel {
        tokens("glm", "4", "7")
        toolReasoningAbility()
    }

    private val GLM_5 = defineModel {
        tokens("glm", "5")
        toolReasoningAbility()
    }

    private val GLM_5_1 = defineModel {
        tokens("glm", "5", "1")
        toolReasoningAbility()
    }

    private val GLM_5_2 = defineModel {
        tokens("glm", "5", "2")
        toolReasoningAbility()
    }

    private val GLM_5_3 = defineModel {
        tokens("glm", "5", "3")
        toolReasoningAbility()
    }

    private val GLM_5_3_FLASH = defineModel {
        tokens("glm", "5", "3", "flash")
        visionInput()
        toolReasoningAbility()
    }

    private val MINIMAX_M2 = defineModel {
        tokens("minimax", "m", "2")
        toolReasoningAbility()
    }

    private val MINIMAX_M2_5 = defineModel {
        tokens("minimax", "m", "2", "5")
        toolReasoningAbility()
    }

    private val MINIMAX_M2_7 = defineModel {
        tokens("minimax", "m", "2", "7")
        toolReasoningAbility()
    }

    private val MINIMAX_M3 = defineModel {
        tokens("minimax", "m", "3")
        visionInput()
        toolReasoningAbility()
    }

    private val XIAOMI_MIMO_V2 = defineModel {
        tokens("mimo", "v", "2")
        toolReasoningAbility()
    }

    private val XIAOMI_MIMO_V2_PRO = defineModel {
        tokens("mimo", "v", "2", "pro")
        toolReasoningAbility()
    }

    private val XIAOMI_MIMO_V2_5 = defineModel {
        tokens("mimo", "v", "2", "5")
        visionInput()
        toolReasoningAbility()
    }

    private val XIAOMI_MIMO_V2_5_PRO = defineModel {
        tokens("mimo", "v", "2", "5", "pro")
        toolReasoningAbility()
    }

    private val XIAOMI_MIMO_V2_6 = defineModel {
        tokens("mimo", "v", "2", "6")
        visionInput()
        toolReasoningAbility()
    }

    private val XIAOMI_MIMO_V3 = defineModel {
        tokens("mimo", "v", "3")
        visionInput()
        toolReasoningAbility()
    }

    private val XIAOMI_MIMO_V3_PRO = defineModel {
        tokens("mimo", "v", "3", "pro")
        visionInput()
        toolReasoningAbility()
    }

    private val HY3 = defineModel {
        tokens("hy", "3")
        toolReasoningAbility()
    }

    private val HY4 = defineModel {
        tokens("hy", "4")
        toolReasoningAbility()
    }

    private val LONGCAT_2 = defineModel {
        tokens("longcat", "2", "0")
        toolReasoningAbility()
    }

    private val MUSE_SPARK = defineModel {
        tokens("muse", "spark")
        visionInput()
        toolReasoningAbility()
    }

    private val MUSE_GLIMMER = defineModel {
        tokens("muse", "glimmer")
        visionInput()
        toolReasoningAbility()
    }

    private val QWEN_MT = defineModel {
        tokens("qwen", "mt")
    }

    private val ALL_MODELS = listOf(
        GPT_3_5,
        GPT4O,
        GPT_4O_AUDIO,
        GPT_AUDIO,
        GPT_4_1,
        OPENAI_O_MODELS,
        GPT_OSS,
        GPT_5,
        GPT_5_1,
        GPT_5_2,
        GPT_5_3,
        GPT_5_4,
        GPT_5_4_MINI,
        GPT_5_4_NANO,
        GPT_5_5,
        GPT_5_6,
        GPT_6,
        GEMINI_20_FLASH,
        GEMINI_2_5_FLASH,
        GEMINI_2_5_PRO,
        GEMINI_2_5_IMAGE,
        GEMINI_3_PRO_IMAGE,
        GEMINI_NANO_BANANA,
        GEMINI_3_PRO,
        GEMINI_3_FLASH,
        GEMINI_3_1_PRO_PREVIEW,
        GEMINI_3_1_PRO_PREVIEW_CUSTOMTOOLS,
        GEMINI_3_1_FLASH_IMAGE,
        GEMINI_3_5,
        GEMINI_4,
        GEMINI_FLASH_LATEST,
        GEMINI_PRO_LATEST,
        CLAUDE_3,
        CLAUDE_4,
        CLAUDE_4_5,
        CLAUDE_SONNET_4_6,
        CLAUDE_OPUS_4_6,
        CLAUDE_OPUS_4_7,
        CLAUDE_OPUS_4_8,
        CLAUDE_SONNET_5,
        CLAUDE_OPUS_5,
        CLAUDE_SONNET_5_5,
        CLAUDE_OPUS_5_5,
        DEEPSEEK_V3_MODEL,
        DEEPSEEK_CHAT,
        DEEPSEEK_R1_MODEL,
        DEEPSEEK_REASONER,
        DEEPSEEK_FLASH,
        DEEPSEEK_V4_FLASH,
        DEEPSEEK_V4_FLASH_VISION_EXP,
        DEEPSEEK_V4_1_FLASH,
        DEEPSEEK_V4_PRO,
        DEEPSEEK_V3_1,
        DEEPSEEK_V3_2,
        QWEN_VL,
        QWEN_2_5_VL,
        QWEN_3,
        QWEN_3_VL,
        QWEN_3_5,
        QWEN_3_6,
        QWEN_3_7,
        QWEN_3_8,
        QWEN_3_5_MAX,
        QWEN_3_6_MAX,
        QWEN_3_7_MAX,
        QWEN_3_8_MAX,
        DOUBAO_1_6,
        DOUBAO_1_8,
        DOUBAO_2_0,
        DOUBAO_2_1,
        GROK_4,
        KIMI_K2,
        KIMI_K2_5,
        KIMI_K2_6,
        KIMI_K3,
        KIMI_K3_ALIAS,
        STEP_3,
        STEP_3_7_FLASH,
        STEP_5,
        INTERN_S1,
        GLM_4V,
        GLM_4_6V,
        GLM_4_5,
        GLM_4_6,
        GLM_4_7,
        GLM_5,
        GLM_5_1,
        GLM_5_2,
        GLM_5_3,
        GLM_5_3_FLASH,
        MINIMAX_M2,
        MINIMAX_M2_5,
        MINIMAX_M2_7,
        MINIMAX_M3,
        XIAOMI_MIMO_V2,
        XIAOMI_MIMO_V2_PRO,
        XIAOMI_MIMO_V2_5,
        XIAOMI_MIMO_V2_5_PRO,
        XIAOMI_MIMO_V2_6,
        XIAOMI_MIMO_V3,
        XIAOMI_MIMO_V3_PRO,
        HY3,
        HY4,
        LONGCAT_2,
        MUSE_SPARK,
        MUSE_GLIMMER,
        QWEN_MT,
    )

    val revision = MutableStateFlow(0L)

    @Volatile
    private var catalog: ModelsDevCatalog? = null

    @Volatile
    private var manualCatalogOverride: Boolean = false

    @Volatile
    private var diskFallbackAttempted: Boolean = false

    fun installCatalog(catalog: ModelsDevCatalog?) {
        this.catalog = catalog
        this.manualCatalogOverride = catalog != null
        revision.value = revision.value + 1
    }

    internal fun setCatalogForTest(testCatalog: ModelsDevCatalog?, disableDiskFallback: Boolean) {
        this.catalog = testCatalog
        this.manualCatalogOverride = disableDiskFallback
        this.diskFallbackAttempted = disableDiskFallback
        revision.value = revision.value + 1
    }

    private fun activeCatalog(): ModelsDevCatalog? {
        catalog?.let { return it }
        if (manualCatalogOverride || diskFallbackAttempted) return null
        synchronized(this) {
            catalog?.let { return it }
            if (manualCatalogOverride || diskFallbackAttempted) return null
            diskFallbackAttempted = true
            val candidates = listOf(
                File("src/main/assets/models_dev.json"),
                File("app/src/main/assets/models_dev.json"),
            )
            val file = candidates.firstOrNull { it.isFile } ?: return null
            val loaded = runCatching { file.inputStream().use { ModelsDevCatalog.decode(it) } }.getOrNull()
            if (loaded != null) {
                catalog = loaded
                revision.value = revision.value + 1
            }
            return loaded
        }
    }

    /**
     * Inspects a model ID against the local models.dev catalog first, falling back
     * to token-scoring DSL rules. Returns `null` when the model is unknown so
     * callers can keep unverified/synthetic IDs in an explicit "unknown" state.
     */
    fun inspect(modelId: String): ModelProfile? {
        val trimmed = modelId.trim()
        if (trimmed.isEmpty()) return null
        val cat = activeCatalog()?.find(trimmed)
        val dsl = resolveModels(trimmed)
        if (cat == null && dsl.isEmpty()) return null
        if (cat != null) {
            return cat.copy(
                audio = cat.audio || dsl.any { it.audio },
                video = cat.video || dsl.any { it.video },
                contextLength = cat.contextLength ?: dsl.firstNotNullOfOrNull { it.contextLength },
            )
        }
        val imageOut = dsl.any { it.imageOutput }
        return ModelProfile(
            vision = dsl.any { it.vision },
            imageOutput = imageOut,
            imageOnlyOutput = false,
            audio = dsl.any { it.audio },
            video = dsl.any { it.video },
            tools = dsl.any { it.tools },
            reasoning = dsl.any { it.reasoning },
            contextLength = dsl.firstNotNullOfOrNull { it.contextLength },
        )
    }

    private fun resolveModels(modelId: String): List<ModelDefinition> {
        val tokens = tokenizeModelId(modelId)
        var bestScore: Int? = null
        val matches = mutableListOf<ModelDefinition>()
        for (model in ALL_MODELS) {
            val score = model.matchScore(modelId, tokens) ?: continue
            when {
                bestScore == null || score > bestScore -> {
                    bestScore = score
                    matches.clear()
                    matches.add(model)
                }
                score == bestScore -> matches.add(model)
            }
        }
        return matches
    }
}
