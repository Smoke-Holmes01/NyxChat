package io.nyxchat.android

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

private val reservedHeaders = setOf(
    "host", "authorization", "proxy-authorization", "x-api-key", "x-goog-api-key", "cookie",
    "content-length", "transfer-encoding", "connection", "upgrade", "te", "trailer", "expect",
    "content-type", "content-encoding", "accept", "accept-encoding", "user-agent", "anthropic-version"
)

internal fun providerHeaders(raw: String): Map<String, String> {
    if (raw.isBlank()) return emptyMap()
    if (raw.length > 12000) throw Problem("请求头不能超过 12000 个字符")
    val values = try { Json.decodeFromString<Map<String, String>>(raw) }
        catch (_: Exception) { throw Problem("请填写 JSON 对象，请求头的名称和值都需要用双引号包围") }
    if (values.size > 32 || values.keys.distinctBy { it.lowercase() }.size != values.size)
        throw Problem("请求头重复或超过 32 项")
    for ((name, value) in values) {
        if (!name.matches(Regex("[a-zA-Z][a-zA-Z0-9_-]{0,79}")) || name.lowercase() in reservedHeaders)
            throw Problem("请求头名称无效或与内置字段冲突")
        if (value.isBlank() || value.any { it.code !in 32..126 })
            throw Problem("请求头值请使用非空的可打印 ASCII 字符")
    }
    return values
}

private val Provider.headerBinding get() = "provider-headers:$id:$base"
internal fun Provider.headersText() = sealedHeaders?.let { Vault.open(it, headerBinding) }.orEmpty()
internal fun Provider.withHeaders(raw: String): Provider {
    val map = providerHeaders(raw)
    return copy(sealedHeaders = if (map.isEmpty()) null else Vault.seal(Json.encodeToString(map), headerBinding))
}

internal fun Provider.checkHeadersFor(saved: Provider?) {
    if (saved != null && base != saved.base && sealedHeaders != null)
        throw Problem("地址已变更，请先在高级设置清除原请求头，再保存新地址")
}

private val fieldName = Regex("[A-Za-z0-9_-]{1,80}(?:\\.[A-Za-z0-9_-]{1,80}){0,11}")
internal fun Provider.checkBalance() {
    if (balancePath == null && balanceField == null && balanceUnit == null) return
    if (balancePath.isNullOrBlank() || balancePath.length > 512 || balancePath.contains("..") ||
        balanceField == null || !fieldName.matches(balanceField) || (balanceUnit?.length ?: 0) > 20 ||
        balanceUnit?.any { it.isISOControl() } == true) throw Problem("请检查余额接口路径、字段和单位")
    endpoint(this, balancePath)
}

internal fun Provider.balanceValue(json: String): String {
    checkBalance()
    var node = try { Json.parseToJsonElement(json) }
        catch (_: Exception) { throw Problem("余额接口未返回 JSON") }
    for (key in (balanceField ?: throw Problem("请先设置余额查询")).split('.')) {
        node = when (val current = node) {
            is JsonArray -> key.toIntOrNull()?.let { current.getOrNull(it) }
            is JsonObject -> current[key]
            else -> null
        } ?: throw Problem("未找到余额字段，请核对 JSON 路径")
    }
    val value = (node as? JsonPrimitive)?.contentOrNull?.trim()
        ?.takeIf { it.length in 1..64 && it.toBigDecimalOrNull() != null }
        ?: throw Problem("余额字段不是有效数字")
    return listOfNotNull(value, balanceUnit?.takeIf { it.isNotBlank() }).joinToString(" ")
}

internal suspend fun OpenAI.balance(provider: Provider): String {
    provider.checkBalance()
    val url = endpoint(provider, provider.balancePath ?: throw Problem("未配置余额查询"))
    return perform(provider.authorize(url, Vault.open(provider)).get().build()) { response ->
        if (response.source().request(256 * 1024L + 1)) throw Problem("余额响应过大")
        provider.balanceValue(response.string())
    }
}

internal val deepSeek = Provider(name = "DeepSeek", base = "https://api.deepseek.com",
    balancePath = "user/balance", balanceField = "balance_infos.0.total_balance")
internal val grok = Provider(name = "Grok", base = "https://api.x.ai/v1")
internal val grokWeb = grok.switchTo(Protocol.RESPONSES).copy(name = "Grok 联网")
internal val azureWeb = Provider(name = "Azure 联网", base = "").switchTo(Protocol.RESPONSES)

@Serializable
internal data class SharedModel(
    val remote: String, val alias: String = "", val window: Int = 0,
    val vision: Boolean? = null, val reasoning: Boolean? = null, val tools: Boolean? = null,
    val audio: Boolean? = null, val video: Boolean? = null,
    val kind: ModelKind? = null, val output: ReplyFormat? = null,
) {
    fun create(owner: String) = Model(provider = owner, remote = remote, alias = alias, window = window,
        vision = vision, reasoning = reasoning, tools = tools, audio = audio, video = video, kind = kind, output = output)
}

// Sharing uses an explicit allowlist. Backups have a different format that carries credentials.
@Serializable
internal data class ProviderCard(
    val format: String, val name: String, val base: String, val protocol: Protocol = Protocol.CHAT,
    val chatPath: String = protocol.path, val modelsPath: String = "models",
    val cacheTtl: String? = null, val models: List<SharedModel> = emptyList(),
    val apiKey: String? = null,
) {
    fun create() = Provider(name = name, base = base, chatPath = chatPath, modelsPath = modelsPath,
        protocol = protocol, cacheTtl = cacheTtl, enabled = false)

    fun validate(): ProviderCard {
        fun valid(value: String, max: Int) = value.length in 1..max && value == value.trim() &&
            value.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
        if (format != "nyxchat-provider-v1" || !valid(name, 100) || !valid(base, 2048) ||
            !valid(chatPath, 512) || !valid(modelsPath, 512) || models.size > 500 ||
            models.distinctBy { it.remote }.size != models.size ||
            models.any { !valid(it.remote, 256) || it.window < 0 || it.alias.isNotEmpty() && !valid(it.alias, 128) } ||
            apiKey != null && (!valid(apiKey, 4096) || apiKey.any { it.code !in 33..126 }))
            throw Problem("服务商配置格式无效，或模型过多、重复")
        if (protocol == Protocol.CHATGPT) throw Problem("请直接在本机登录 ChatGPT")
        if (protocol == Protocol.VERTEX && apiKey != null) throw Problem("服务账号仅允许从本机文件导入")
        val draft = create()
        draft.validateProtocol()
        endpoint(draft, chatPath)
        endpoint(draft, modelsPath)
        return this
    }
    fun encode(): String = Json.encodeToString(validate()).also {
        if (it.toByteArray().size > 256 * 1024) throw Problem("配置超过 256 KiB，请减少模型数量")
    }
}

internal fun Provider.card(models: List<Model>) = ProviderCard("nyxchat-provider-v1", name.trim(), base,
    protocol, chatPath, modelsPath, cacheTtl, models.filter { it.provider == id }.map {
        SharedModel(it.remote, it.alias, it.window, it.vision, it.reasoning, it.tools, it.audio, it.video, it.kind, it.output)
    })

internal fun decodeProviderCard(raw: String): ProviderCard {
    if (raw.length > 256 * 1024 || raw.toByteArray().size > 256 * 1024) throw Problem("配置超过 256 KiB")
    return try { Json.decodeFromString<ProviderCard>(raw.trim().removePrefix("\uFEFF")).validate() }
    catch (e: Problem) { throw e }
    catch (_: Exception) { throw Problem("无法识别，请使用 NyxChat 服务商二维码或 JSON 配置") }
}

internal fun NyxDatabase.importCard(card: ProviderCard, includeKey: Boolean): Provider {
    val draft = card.validate().create()
    val imported = draft.copy(encryptedKey = Vault.seal(if (includeKey) card.apiKey.orEmpty() else "", draft.id))
    runInTransaction {
        val dao = store()
        dao.put(imported)
        card.models.forEach { dao.put(it.create(imported.id)) }
    }
    return imported
}

enum class TestMode(val label: String) { STREAM("流式"), SINGLE("非流式"), TOOL("工具调用") }

internal suspend fun OpenAI.diagnose(target: Target, mode: TestMode, partial: (String) -> Unit): String {
    if (target.model.isDrawing()) throw Problem("绘图模型请通过聊天绘图进行测试")
    val key = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Vault.open(target.provider) }
    if (mode == TestMode.TOOL) {
        val tool = LocalTool.TIME.spec()
        val result = decide(target, key, listOf(Line(USER, "请调用 ${tool.name} 获取当前时间，只发出一次工具调用。")),
            Assistant(), null, ToolSession(listOf(tool)))
        if (result.calls.singleOrNull()?.name != tool.name)
            throw Problem("接口已响应，但没有返回预期的工具调用")
        return "已收到 ${tool.name} 调用，未执行本机操作"
    }
    var sample = ""
    complete(target, key, listOf(Line(USER, "请只回答 OK")), mode == TestMode.STREAM, strictMode = true).collect {
        sample = (sample + it.text).take(200)
        partial(sample)
    }
    return sample
}
