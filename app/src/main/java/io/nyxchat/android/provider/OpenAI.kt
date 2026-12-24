package io.nyxchat.android

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSource
import okio.BufferedSink
import java.io.File
import java.io.FilterOutputStream
import java.util.Base64
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

fun Throwable.explain() = when (this) {
    is Problem -> detail
    is SocketTimeoutException -> "等待服务商超时，请手动重试"
    is IOException -> "连接中断，请检查网络与接口地址"
    else -> "操作失败，请检查配置、存储或服务商返回格式"
}

fun endpoint(provider: Provider, path: String): HttpUrl {
    val base = provider.base.trim().toHttpUrlOrNull() ?: throw Problem("请填写完整服务地址")
    if (!base.isHttps && base.host !in setOf("127.0.0.1", "localhost", "::1"))
        throw Problem("请使用 HTTPS 地址")
    if (base.username.isNotEmpty() || base.password.isNotEmpty() || base.query != null ||
        base.fragment != null || path.isBlank() || "://" in path || '?' in path || '#' in path)
        throw Problem("请分开填写服务地址和接口路径，不要包含凭据或查询参数")
    return base.newBuilder().addPathSegments(path.trim().trimStart('/')).build()
}

data class Delta(
    val text: String = "", val tokens: Long? = null,
    val input: Long? = null, val output: Long? = null,
    val cached: Long? = null, val thought: String = "",
    val sources: List<Reference> = emptyList(),
)
// The database uses zero for an unknown window. Never reinterpret a malformed
// limit by stripping a minus sign, punctuation or overflowing digits.
internal fun String.positiveWindow(): Int? = trim().takeIf { text ->
    text.isNotEmpty() && text.all { it in '0'..'9' }
}?.toIntOrNull()?.takeIf { it > 0 }

data class Remote(val name: String, val window: Int?, val vision: Boolean?, val reasoning: Boolean?, val tools: Boolean?,
    val audio: Boolean? = null, val video: Boolean? = null, val displayName: String? = null) {
    fun update(old: Model): Model {
        val profile = ModelRegistry.inspect(name)
        return old.copy(
            alias = old.alias.ifBlank { displayName.orEmpty() },
            window = old.window.takeIf { it > 0 } ?: (window ?: profile?.contextLength ?: 0).coerceAtLeast(0),
            autoVision = vision ?: profile?.vision,
            autoReasoning = reasoning ?: profile?.reasoning,
            autoTools = tools ?: profile?.tools,
            autoAudio = audio ?: profile?.audio,
            autoVideo = video ?: profile?.video,
        )
    }
}

internal fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.obj(key: String) = get(key) as? JsonObject
internal fun JsonObject.array(key: String) = get(key) as? JsonArray

fun parseModels(body: String): List<Remote> {
    val data = Json.parseToJsonElement(body).jsonObject.array("data") ?: throw Problem("模型列表格式无法识别")
    return data.mapNotNull { element ->
        val item = element.jsonObject
        val id = item.string("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val caps = item.obj("capabilities") ?: item
        val inputs = item.obj("architecture")?.array("input_modalities") ?: item.array("input_modalities")
        val params = item.array("supported_parameters")
        Remote(id, item.string("context_length")?.positiveWindow(),
            caps.string("vision")?.toBooleanStrictOrNull() ?: inputs?.contains(JsonPrimitive("image")),
            caps.string("reasoning")?.toBooleanStrictOrNull() ?: params?.contains(JsonPrimitive("reasoning")),
            caps.string("tools")?.toBooleanStrictOrNull() ?: params?.contains(JsonPrimitive("tools")),
            caps.string("audio")?.toBooleanStrictOrNull() ?: inputs?.contains(JsonPrimitive("audio")),
            caps.string("video")?.toBooleanStrictOrNull() ?: inputs?.contains(JsonPrimitive("video")))
    }.distinctBy { it.name }.sortedBy { it.name }
}

fun failure(code: Int, description: String): Problem {
    val message = when {
        code == 401 || code == 403 -> "鉴权失败，请检查密钥和模型权限"
        code == 429 -> "服务商限流或额度不足，请稍后重试"
        Regex("context_length|context (window|length)|too many tokens|maximum.*tokens|上下文超", RegexOption.IGNORE_CASE)
            .containsMatchIn(description) -> "上下文超限，请切换大窗口模型或手动压缩历史"
        code == 404 -> "找不到接口或模型，请检查路径和模型 ID"
        code >= 500 -> "服务商暂时不可用（$code）"
        code == 0 -> "生成中断，服务商返回错误"
        else -> "请求被拒绝（$code），请检查模型及参数"
    }
    return Problem(message)
}

fun payload(model: String, lines: List<Line>, stream: Boolean, params: Assistant? = null, image: (String) -> String) = buildJsonObject {
    put("model", model)
    put("stream", stream)
    params?.effort?.let { put("reasoning_effort", it) }
    params?.temperature?.let { put("temperature", it) }
    params?.topP?.let { put("top_p", it) }
    params?.maxTokens?.let { put("max_completion_tokens", it) }
    if (stream) putJsonObject("stream_options") { put("include_usage", true) }
    putJsonArray("messages") {
        for (line in lines) addJsonObject {
            put("role", line.role)
            line.thought?.let { put("reasoning_content", it) }
            if (line.images.isEmpty() && line.media.isEmpty()) put("content", line.text) else putJsonArray("content") {
                if (line.text.isNotEmpty()) addJsonObject {
                    put("type", "text")
                    put("text", line.text)
                }
                for (file in line.media) addJsonObject {
                    val kind = file.mediaKind()
                    if (!Protocol.CHAT.accepts(kind)) throw Problem("此接口仅支持 MP3 或 WAV 音频")
                    put("type", "input_audio")
                    putJsonObject("input_audio") {
                        put("format", kind.ext)
                        put("data", image(file))
                    }
                }
                for (file in line.images) addJsonObject {
                    put("type", "image_url")
                    putJsonObject("image_url") { put("url", "data:image/jpeg;base64," + image(file)) }
                }
            }
        }
    }
}

internal fun decodeChat(root: JsonObject): Pair<Delta, Boolean> {
    val usage = root.obj("usage")
    val input = usage?.string("prompt_tokens")?.toLongOrNull()
    val output = usage?.string("completion_tokens")?.toLongOrNull()
    val tokens = if (input != null && output != null) input + output else usage?.string("total_tokens")?.toLongOrNull()
    val choice = root.array("choices")?.firstOrNull() as? JsonObject
    val content = choice?.obj("delta") ?: choice?.obj("message")
    val text = content?.string("content").orEmpty()
    val thought = content?.string("reasoning_content") ?: content?.string("reasoning").orEmpty()
    val cached = (usage?.obj("prompt_tokens_details")?.string("cached_tokens")
        ?: usage?.string("prompt_cache_hit_tokens"))?.toLongOrNull()
    return Delta(text, tokens, input, output, cached, thought) to (choice?.string("finish_reason") != null)
}

suspend fun parseCompletion(source: BufferedSource, stream: Boolean, protocol: Protocol = Protocol.CHAT, emit: suspend (Delta) -> Unit) {
    val decoder = Events(protocol, stream)
    var hasBody = false
    var finished = !stream
    suspend fun event(data: String) {
        val (d, end) = decoder.decode(data)
        if (d.text.isNotEmpty()) hasBody = true
        if (end) finished = true
        if (d != Delta()) emit(d)
        decoder.interruption?.let { throw it }
    }
    if (!stream) event(source.readUtf8()) else {
        val parts = mutableListOf<String>()
        while (true) {
            val line = source.readUtf8Line()
            if (line == null || line.isBlank()) {
                if (parts.isNotEmpty()) {
                    val data = parts.joinToString("\n").trim()
                    parts.clear()
                    if (data == "[DONE]" && protocol == Protocol.CHAT) {
                        finished = true
                        break
                    }
                    if (data.isNotBlank()) event(data)
                    if (finished && protocol != Protocol.CHAT && !protocol.geminiFormat) break
                }
                if (line == null) break
            } else if (line.startsWith("data:")) {
                parts.add(line.removePrefix("data:").trimStart())
            }
        }
    }
    if (!finished) throw Problem("回复流意外中断，已保留收到的内容")
    if (!hasBody) throw Problem("未收到回复正文，请检查模型或接口格式")
}

/** Keep images out of the in-memory JSON, including when replaying long histories. */
internal class ChatBody(model: String, lines: List<Line>, stream: Boolean, params: Assistant? = null, provider: Provider = Provider(), web: WebMode? = null, tools: ToolSession? = null, output: ReplyFormat? = null, image: (String) -> File) : RequestBody() {
    private val marker = uid()
    private val photos = mutableListOf<File>()
    private val parts = provider.encodeChat(model, lines.formatted(output), stream, params) { name ->
        val file = image(name)
        if (!file.isFile) throw Problem("附件缺失，请重新选择")
        photos.add(file)
        marker
    }.output(provider.protocol, output).withWeb(provider.protocol, web, provider.base).withTools(provider.protocol, tools).toString().split(marker).map { it.toByteArray() }

    init {
        if (lines.any { it.media.isNotEmpty() } && contentLength() > 20L * 1024 * 1024)
            throw Problem("含音视频的请求超过 20 MiB，请减少附件或历史条数")
    }

    override fun contentType() = "application/json".toMediaType()
    override fun contentLength() = parts.sumOf { it.size.toLong() } +
        photos.sumOf { 4L * ((it.length() + 2) / 3) }
    override fun isOneShot() = true

    override fun writeTo(sink: BufferedSink) {
        val target = object : FilterOutputStream(sink.outputStream()) {
            override fun close() = Unit
            override fun write(bytes: ByteArray, offset: Int, length: Int) = out.write(bytes, offset, length)
        }
        photos.forEachIndexed { index, photo ->
            sink.write(parts[index])
            Base64.getEncoder().wrap(target).use { encoded ->
                photo.inputStream().use { it.copyTo(encoded) }
            }
        }
        sink.write(parts.last())
    }
}

fun Options.checkNetwork() {
    if (proxyType != null && (proxyType !in listOf("HTTP", "SOCKS5") ||
        (proxyPort ?: 0) !in 1..65535 || proxyHost.isNullOrBlank() ||
        !proxyHost.matches(Regex("[a-zA-Z0-9.:-]{1,253}"))))
        throw Problem("请填写代理主机名或 IP 和有效端口，不要包含协议、路径或凭据")
    if (userAgent != null && (userAgent.length > 256 || userAgent.any { it.code !in 32..126 }))
        throw Problem("User-Agent 请使用 256 个以内的可打印 ASCII 字符")
}

class OpenAI internal constructor(
    internal val image: (String) -> File,
    private val network: suspend () -> Options,
    private val client: OkHttpClient,
) {
    constructor(image: (String) -> File, network: suspend () -> Options) : this(image, network,
        OkHttpClient.Builder().readTimeout(120, TimeUnit.SECONDS).connectTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).followRedirects(false).build())
    constructor(image: (String) -> File) : this(image, { Options() })

    internal var accounts: ChatGptAccounts? = null
    internal var nyx: NyxAi? = null
    private val vertex = VertexTokens { request ->
        try {
            perform(request) { body ->
                if (body.source().request(65537)) throw Problem("Google 令牌响应过大")
                body.string()
            }
        } catch (_: Problem) { throw Problem("Google 认证失败，请检查服务账号授权、密钥和设备时间") }
    }

    internal suspend fun authorized(provider: Provider, url: HttpUrl, key: String): Request.Builder =
        if (provider.managedNyx) nyx?.authorize(provider, url) ?: throw Problem("请先登录 NyxAI")
        else if (provider.protocol == Protocol.VERTEX) vertex.authorize(provider, url)
        else if (provider.protocol == Protocol.CHATGPT)
            accounts?.authorize(provider, url) ?: throw Problem("请先登录 ChatGPT")
        else provider.authorize(url, key)

    internal suspend fun <T> perform(
        request: Request,
        settings: Options? = null,
        probe: Boolean = false,
        responseHeaders: ((Headers) -> Unit)? = null,
        inspect: (suspend (Response) -> Unit)? = null,
        consume: suspend (ResponseBody) -> T,
    ): T = withContext(Dispatchers.IO) {
        val options = settings ?: network()
        options.checkNetwork()
        val route = when (options.proxyType) {
            null -> client
            else -> {
                val type = if (options.proxyType == "HTTP") java.net.Proxy.Type.HTTP else java.net.Proxy.Type.SOCKS
                val address = java.net.InetSocketAddress.createUnresolved(options.proxyHost!!, options.proxyPort!!)
                client.newBuilder().proxy(java.net.Proxy(type, address)).build()
            }
        }
        val outbound = options.userAgent?.takeIf { it.isNotBlank() }?.let {
            request.newBuilder().header("User-Agent", it).build()
        } ?: request
        // A network interceptor runs after connection establishment, before request headers.
        // Never replay a write or a nested failure while consuming a response (e.g. legacy SSE).
        var connecting = false
        val transport = if (options.retryConnect == true) route.newBuilder()
            .addNetworkInterceptor { chain ->
                connecting = false
                chain.proceed(chain.request())
            }.build() else route
        suspend fun attempt(): T {
            val call = transport.newCall(outbound)
            val watcher = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                ensureActive()
                val tag = outbound.tag(PlanRequest::class.java)
                if (tag != null) checkNotNull(accounts).start(call, tag)
                connecting = true
                return call.execute().use { response ->
                    connecting = false
                    inspect?.invoke(response)
                    if (tag != null) {
                        try {
                            if (!response.isSuccessful) throw chatGptFailure(response.code, response.peekBody(8192).string())
                            return@use consume(response.body)
                        } catch (e: Problem) {
                            if (e.serviceCode == "subscription_sharing_usage_limit_exceeded") checkNotNull(accounts).pause(tag)
                            val requestId = response.header("x-request-id")?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,100}")) }
                            val info = listOfNotNull("HTTP ${response.code}", e.serviceCode, requestId).joinToString(" · ")
                            throw Problem("${e.detail}\n$info", e.serviceCode)
                        }
                    }
                    if (response.code == 401) vertex.rejected(outbound)
                    if (!response.isSuccessful && !(probe && response.code in listOf(401, 403))) throw failure(response.code, response.peekBody(8192).string())
                    responseHeaders?.invoke(response.headers)
                    consume(response.body)
                }
            } finally {
                accounts?.finish(call)
                watcher.cancel()
            }
        }

        try {
            attempt()
        } catch (e: IOException) {
            // Never replay responses, rejected requests or interrupted streams.
            if (!connecting || options.retryConnect != true ||
                (e !is java.net.ConnectException && e !is java.net.UnknownHostException)) throw e
            ensureActive()
            delay(700)
            attempt()
        }
    }

    suspend fun probe(provider: Provider, options: Options) = perform(
        if (provider.protocol.localAccount) Request.Builder().url(provider.catalogUrl()).build()
        else provider.copy(sealedHeaders = null).authorize(provider.catalogUrl(), "").build(), options, probe = true
    ) { Unit }

    suspend fun models(provider: Provider, key: String): List<Remote> {
        val url = provider.catalogUrl()
        val found = mutableListOf<Remote>()
        val seen = mutableSetOf<String>()
        var pageUrl = url
        repeat(30) {
            val page = perform(authorized(provider, pageUrl, key).build()) { provider.protocol.modelPage(it.string()) }
            found.addAll(page.models)
            val next = page.next?.takeIf { it.isNotBlank() }
                ?: return found.distinctBy { it.name }.let { if (provider.protocol == Protocol.CHATGPT) it else it.sortedBy { m -> m.name } }
            if (!seen.add(next)) throw Problem("模型列表分页重复，请手动添加模型")
            val field = if (provider.protocol.geminiFormat) "pageToken" else "after_id"
            pageUrl = url.newBuilder().addQueryParameter(field, next).build()
        }
        throw Problem("模型列表页数过多，请手动添加模型")
    }

    fun complete(target: Target, key: String, lines: List<Line>, stream: Boolean, params: Assistant? = null, web: WebMode? = null, strictMode: Boolean = false): Flow<Delta> = channelFlow {
        val plan = target.provider.protocol == Protocol.CHATGPT
        if (plan && strictMode && !stream) throw Problem("ChatGPT 仅支持流式请求")
        val json = ChatBody(target.model.remote, lines, stream, params, target.provider, web, output = if (params != null) target.model.output else null, image = image)
        val http = authorized(target.provider, target.provider.chatUrl(target.model.remote, stream), key)
            .post(json).build()
        perform(http) { body ->
            val sse = body.contentType()?.subtype
            val streamingResponse = sse == "event-stream" || stream && sse != "json"
            if (strictMode && stream != streamingResponse) throw Problem(
                if (stream) "服务商返回了整段 JSON，未通过流式测试" else "服务商返回了事件流，未通过非流式测试"
            )
            if (plan && !stream) {
                val result = body.source().chatGptResult()
                parseCompletion(okio.Buffer().writeUtf8(result), false, Protocol.CHATGPT) { send(it) }
            } else parseCompletion(body.source(), plan || streamingResponse, target.provider.protocol) { send(it) }
        }
    }.flowOn(Dispatchers.IO)
}
