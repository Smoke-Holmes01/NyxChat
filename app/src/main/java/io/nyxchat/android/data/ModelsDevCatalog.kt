package io.nyxchat.android

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.InputStream
import java.io.OutputStream

internal data class ModelProfile(
    val vision: Boolean,
    val imageOutput: Boolean,
    val imageOnlyOutput: Boolean,
    val audio: Boolean,
    val video: Boolean,
    val tools: Boolean,
    val reasoning: Boolean,
    val contextLength: Int?,
)

/**
 * Slimmed local catalog parsed from models.dev (https://models.dev/api.json).
 *
 * The same model can appear under multiple providers with different ID styles
 * (for example `claude-sonnet-4-5` and `anthropic/claude-sonnet-4.5`).
 * Each entry is indexed by full ID, bare name after `/`, and `canonical_model_id`;
 * conflicting provider annotations are merged by majority vote (ties favor support).
 */
internal class ModelsDevCatalog private constructor(
    private val providers: Map<String, ModelsDevProvider>,
) {
    private val index: Map<String, ModelProfile> = buildIndex(providers)

    val size: Int get() = index.size

    fun find(modelId: String): ModelProfile? {
        val id = modelId.trim().lowercase().removePrefix("models/")
        if (id.isEmpty()) return null
        val name = id.substringAfterLast('/')
        val base = name.substringBefore(':')
        val slug = base.replace(WHITESPACE_REGEX, "-")
        return index[id]
            ?: index[id.substringBefore(':')]
            ?: index[name]
            ?: index[base]
            ?: index[slug]
            ?: index[slug.replace('.', '-')]
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun encodeTo(output: OutputStream) {
        catalogJson.encodeToStream(providers, output)
    }

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")

        @OptIn(ExperimentalSerializationApi::class)
        fun decode(input: InputStream): ModelsDevCatalog {
            val providers = catalogJson.decodeFromStream<Map<String, ModelsDevProvider>>(input)
            return ModelsDevCatalog(providers.mapValues { (_, provider) -> provider.slim() })
        }
    }
}

private val catalogJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
}

@Serializable
private data class ModelsDevProvider(
    val models: Map<String, ModelsDevModel> = emptyMap(),
) {
    fun slim() = copy(models = models.mapValues { (_, model) -> model.slim() })
}

@Serializable
private data class ModelsDevModel(
    val modalities: ModelsDevModalities = ModelsDevModalities(),
    @SerialName("tool_call")
    val toolCall: Boolean = false,
    val reasoning: Boolean = false,
    val limit: ModelsDevLimit? = null,
    @SerialName("canonical_model_id")
    val canonicalModelId: String? = null,
) {
    fun slim() = copy(
        modalities = ModelsDevModalities(
            input = modalities.input.filter { it in USED_MODALITIES },
            output = modalities.output.filter { it in USED_MODALITIES },
        ),
        limit = limit?.takeIf { it.context != null },
    )
}

@Serializable
private data class ModelsDevModalities(
    val input: List<String> = listOf("text"),
    val output: List<String> = listOf("text"),
)

@Serializable
private data class ModelsDevLimit(
    val context: Int? = null,
)

private val USED_MODALITIES = setOf("text", "image", "audio", "video")

private class Votes {
    var total = 0
    var imageInput = 0
    var audioInput = 0
    var videoInput = 0
    var imageOutput = 0
    var textOutput = 0
    var tool = 0
    var reasoning = 0
    val contexts = HashMap<Int, Int>()

    fun add(model: ModelsDevModel) {
        total += 1
        val input = model.modalities.input
        val output = model.modalities.output
        if ("image" in input) imageInput += 1
        if ("audio" in input) audioInput += 1
        if ("video" in input) videoInput += 1
        if ("image" in output) imageOutput += 1
        if ("text" in output) textOutput += 1
        if (model.toolCall) tool += 1
        if (model.reasoning) reasoning += 1
        model.limit?.context?.takeIf { it > 0 }?.let { contexts.merge(it, 1, Int::plus) }
    }

    // Provider omissions are more common than false positives, so ties count as supported.
    private fun majority(count: Int) = total > 0 && count * 2 >= total

    fun toProfile(): ModelProfile {
        val imageOut = majority(imageOutput)
        val textOut = majority(textOutput)
        return ModelProfile(
            vision = majority(imageInput),
            imageOutput = imageOut,
            imageOnlyOutput = imageOut && !textOut,
            audio = majority(audioInput),
            video = majority(videoInput),
            tools = majority(tool),
            reasoning = majority(reasoning),
            contextLength = contexts.maxWithOrNull(compareBy({ it.value }, { it.key }))?.key,
        )
    }
}

private fun buildIndex(providers: Map<String, ModelsDevProvider>): Map<String, ModelProfile> {
    val votes = HashMap<String, Votes>()
    for (provider in providers.values) {
        for ((id, model) in provider.models) {
            val keys = buildSet {
                val lower = id.lowercase()
                add(lower)
                add(lower.substringAfterLast('/'))
                model.canonicalModelId?.lowercase()?.let {
                    add(it)
                    add(it.substringAfterLast('/'))
                }
            }
            for (key in keys) {
                if (key.isNotEmpty()) votes.getOrPut(key, ::Votes).add(model)
            }
        }
    }
    return votes.mapValues { (_, vote) -> vote.toProfile() }
}
