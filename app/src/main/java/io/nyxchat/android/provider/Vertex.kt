package io.nyxchat.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.InputStream
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

private const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
private const val VERTEX_SCOPE = "https://www.googleapis.com/auth/cloud-platform"
private const val MAX_CREDENTIAL_SIZE = 32768
private val projectPattern = Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]|[0-9]{6,24}")
private val regionPattern = Regex("global|[a-z]{2,16}-[a-z]{2,16}[1-9][0-9]?")
private val vertexModel = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,254}")

internal data class VertexLocation(val project: String, val region: String) {
    private val host get() = if (region == "global") "aiplatform.googleapis.com" else "$region-aiplatform.googleapis.com"
    fun base(): String {
        if (!projectPattern.matches(project)) throw Problem("请填写有效的 Google Cloud 项目 ID 或项目编号")
        if (!regionPattern.matches(region)) throw Problem("请填写 global 或区域名称，例如 us-central1")
        return "https://$host/v1/projects/$project/locations/$region/publishers/google"
    }
    fun catalog(): HttpUrl = "https://$host/v1beta1/publishers/google/models".toHttpUrl()
}

internal fun Provider.vertexLocation(): VertexLocation {
    if (protocol != Protocol.VERTEX || chatPath != "models" || modelsPath != "models" ||
        sealedHeaders != null || cacheTtl != null || balancePath != null || balanceField != null || balanceUnit != null)
        throw Problem("Vertex AI 仅支持内置 Google 接口")
    val components = base.split('/')
    if (components.size != 10) throw Problem("请填写 Vertex AI 项目与区域")
    val location = VertexLocation(components[5], components[7])
    if (location.base() != base) throw Problem("请检查 Vertex AI 地址")
    return location
}

internal fun Provider.catalogUrl(): HttpUrl = if (protocol == Protocol.VERTEX) vertexLocation().catalog()
    else endpoint(this, modelsPath)

internal fun vertexPage(root: JsonObject): ModelPage {
    val models = root.array("publisherModels") ?: if (root.isEmpty()) JsonArray(emptyList())
        else throw Problem("无法读取 Vertex AI 模型目录，请手动添加模型 ID")
    return ModelPage(models.mapNotNull {
        val name = it.jsonObject.string("name") ?: return@mapNotNull null
        if (!name.startsWith("publishers/google/models/gemini-")) return@mapNotNull null
        val id = name.removePrefix("publishers/google/models/").substringBefore('@')
        if (!vertexModel.matches(id) || "embedding" in id) return@mapNotNull null
        Remote(id, null, null, null, null)
    }, root.string("nextPageToken"))
}

// Only allow the exact Google endpoints constructed by this app. Never take a token URI
// or an arbitrary host from a file, provider card, redirect or backup.
internal fun Provider.checkVertexDestination(url: HttpUrl) {
    val location = vertexLocation()
    val path = url.newBuilder().query(null).build()
    if (path == location.catalog() && url.queryParameterNames.all { it == "pageToken" }) return
    val last = url.pathSegments.last()
    val id = last.substringBefore(':')
    if (!vertexModel.matches(id) || url != chatUrl(id, last.endsWith(":streamGenerateContent")))
        throw Problem("Vertex AI 请求地址不匹配")
}

internal class ServiceAccount private constructor(
    val project: String, val email: String, private val kid: String?, private val key: RSAPrivateKey,
) {
    companion object {
        fun parse(raw: String): ServiceAccount {
            try {
                require(raw.length <= MAX_CREDENTIAL_SIZE)
                val data = Json.parseToJsonElement(raw.trim().removePrefix("\uFEFF")).jsonObject
                require(data.string("type") == "service_account")
                require(data.string("token_uri") == TOKEN_ENDPOINT)
                require(data["universe_domain"] == null || data.string("universe_domain") == "googleapis.com")
                val project = data.string("project_id")!!
                require(projectPattern.matches(project))
                val email = data.string("client_email")!!
                require(email.length < 255 && email.matches(Regex("[A-Za-z0-9._+-]+@[A-Za-z0-9.-]+[.]gserviceaccount[.]com")))
                val kid = data.string("private_key_id")
                require(kid == null || kid.matches(Regex("[a-zA-Z0-9_-]{1,128}")))
                val pem = data.string("private_key")!!.trim()
                require(pem.startsWith("-----BEGIN PRIVATE KEY-----") && pem.endsWith("-----END PRIVATE KEY-----"))
                val bytes = Base64.getDecoder().decode(pem.removeSurrounding("-----BEGIN PRIVATE KEY-----",
                    "-----END PRIVATE KEY-----").filterNot(Char::isWhitespace))
                val key = try { KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(bytes)) as RSAPrivateKey }
                    finally { bytes.fill(0) }
                require(key.modulus.bitLength() in 2048..4096)
                return ServiceAccount(project, email, kid, key)
            } catch (_: Exception) {
                throw Problem("无效的 Google 服务账号 JSON，请检查类型、项目、签名密钥和令牌地址")
            }
        }
    }

    fun exchange(now: Long): Request {
        fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val header = buildJsonObject {
            put("alg", "RS256")
            put("typ", "JWT")
            kid?.let { put("kid", it) }
        }
        val claims = buildJsonObject {
            put("iss", email)
            put("scope", VERTEX_SCOPE)
            put("aud", TOKEN_ENDPOINT)
            put("iat", now)
            put("exp", now + 600)
        }
        val data = listOf(header, claims).joinToString(".") { encode(it.toString().toByteArray()) }
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(key)
            update(data.toByteArray())
            sign()
        }
        val form = FormBody.Builder()
            .add("grant_type", "urn:ietf:params:oauth:grant-type:jwt-bearer")
            .add("assertion", data + "." + encode(signature)).build()
        return Request.Builder().url(TOKEN_ENDPOINT).post(form).build()
    }
}

internal class ImportedAccount(val project: String, val email: String, val encrypted: String)

internal fun InputStream.readServiceAccount(id: String): ImportedAccount {
    val bytes = ByteArray(MAX_CREDENTIAL_SIZE + 1)
    try {
        var size = 0
        while (size < bytes.size) {
            val count = read(bytes, size, bytes.size - size)
            if (count < 0) break
            if (count == 0) throw Problem("无法读取服务账号文件")
            size += count
        }
        if (size > MAX_CREDENTIAL_SIZE) throw Problem("服务账号文件最大为 32 KiB")
        val raw = bytes.decodeToString(0, size)
        val account = ServiceAccount.parse(raw)
        return ImportedAccount(account.project, account.email, Vault.seal(raw, "vertex:$id"))
    } finally { bytes.fill(0) }
}

internal class VertexTokens(
    private val open: (Provider) -> String = { Vault.open(it.encryptedKey, "vertex:${it.id}") },
    private val seconds: () -> Long = { System.currentTimeMillis() / 1000 },
    private val exchange: suspend (Request) -> String,
) {
    private class Cached(val encrypted: String, val token: String, val issued: Long, val expires: Long)
    private val lock = Mutex()
    private val tokens = linkedMapOf<String, Cached>()

    private class Binding(val id: String)

    suspend fun rejected(request: Request) {
        val binding = request.tag(Binding::class.java) ?: return
        lock.withLock {
            val cached = tokens[binding.id] ?: return@withLock
            if (request.header("Authorization") == "Bearer ${cached.token}") tokens.remove(binding.id)
        }
    }

    suspend fun authorize(provider: Provider, url: HttpUrl): Request.Builder = withContext(Dispatchers.IO) {
        provider.checkVertexDestination(url)
        if (provider.encryptedKey.isBlank()) throw Problem("请先导入 Vertex AI 服务账号 JSON")
        val token = lock.withLock {
            val now = seconds()
            tokens.entries.removeAll { now < it.value.issued || now >= it.value.expires - 60 }
            val cached = tokens[provider.id]
            if (cached != null && cached.encrypted == provider.encryptedKey) return@withLock cached.token
            val request = ServiceAccount.parse(open(provider)).exchange(now)
            val body = exchange(request)
            val response = try { Json.parseToJsonElement(body).jsonObject }
                catch (_: Exception) { throw Problem("Google 令牌响应格式无效") }
            val expires = response.string("expires_in")?.toLongOrNull() ?: 0L
            val value = response.string("access_token").orEmpty()
            if (!response.string("token_type").equals("Bearer", true) || expires !in 1..86400 ||
                value.length !in 1..16384 || value.any { it.code !in 33..126 })
                throw Problem("Google 令牌响应缺少有效凭据")
            if (tokens.size >= 8) tokens.remove(tokens.keys.first())
            tokens[provider.id] = Cached(provider.encryptedKey, value, now, now + expires.coerceAtMost(3600))
            value
        }
        Request.Builder().url(url).tag(Binding::class.java, Binding(provider.id)).header("Authorization", "Bearer $token")
    }
}
