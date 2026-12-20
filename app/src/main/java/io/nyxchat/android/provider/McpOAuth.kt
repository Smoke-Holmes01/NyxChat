package io.nyxchat.android

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

private val url64 = Base64.getUrlEncoder().withoutPadding()
private val random = SecureRandom()
internal fun oauthNonce() = url64.encodeToString(ByteArray(32).also(random::nextBytes))
internal fun s256(value: String): String =
    url64.encodeToString(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))

private fun safeEndpoint(value: String?, query: Boolean = false): HttpUrl {
    val url = value?.takeIf { it.length <= 2048 && it.none { c -> c.isWhitespace() || c == '\\' } }
        ?.toHttpUrlOrNull() ?: throw Problem("OAuth 地址无效")
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.fragment != null || !query && url.query != null) throw Problem("OAuth 仅允许不含凭据的 HTTPS 地址")
    return url
}

private fun HttpUrl.origin() = newBuilder().encodedPath("/").query(null).build()
private fun HttpUrl.resourceName() = if (encodedPath == "/") toString().removeSuffix("/") else toString()
private fun HttpUrl.wellKnown(name: String, nested: Boolean): HttpUrl {
    val tail = if (nested && encodedPath != "/") encodedPath else ""
    return origin().newBuilder().encodedPath("/.well-known/$name$tail").build()
}

private fun JsonObject.strings(name: String) = array(name).orEmpty().map {
    (it as? JsonPrimitive)?.takeIf { item -> item.isString }?.content ?: throw Problem("OAuth 元数据格式无效")
}

internal fun scopeList(raw: String): String {
    val words = raw.trim(' ').split(' ').filter { it.isNotEmpty() }.distinct()
    if (raw.length > 2048 || words.size > 100 || words.any { word ->
        word.any { it.code !in 33..126 || it == '"' || it == '\\' }
    }) throw Problem("OAuth 权限范围格式无效")
    return words.joinToString(" ")
}

internal class McpResource(val name: String, val issuers: List<String>, val scopes: String)

internal class McpAuthority(
    val resource: McpResource, val issuer: String, val authorize: HttpUrl,
    val token: HttpUrl, val register: HttpUrl?, val requireIssuer: Boolean,
) {
    // Distinct redirects prevent a response for one issuer being redeemed at another.
    val redirect = "io.nyxchat.android://oauth/mcp/" + s256(issuer)
}

internal class McpAttempt(
    val authority: McpAuthority, val clientId: String, val scope: String,
    val state: String = oauthNonce(), val verifier: String = oauthNonce(),
) {
    fun browser(): HttpUrl = authority.authorize.newBuilder().apply {
        addQueryParameter("response_type", "code")
        addQueryParameter("client_id", clientId)
        addQueryParameter("redirect_uri", authority.redirect)
        addQueryParameter("resource", authority.resource.name)
        addQueryParameter("state", state)
        addQueryParameter("code_challenge", s256(verifier))
        addQueryParameter("code_challenge_method", "S256")
        if (scope.isNotEmpty()) addQueryParameter("scope", scope)
    }.build()

    // Ignore unrelated links. Consume a real callback once, including a denial.
    fun callback(value: String): String? {
        if (value.length > 16384 || value.substringBefore('?') != authority.redirect || '#' in value) return null
        val raw = runCatching { URI(value).rawQuery }.getOrNull() ?: return null
        val query = ("https://callback.invalid/?$raw").toHttpUrlOrNull() ?: return null
        if (query.queryParameterValues("state").singleOrNull() != state) return null
        if (authority.requireIssuer || "iss" in query.queryParameterNames) {
            if (query.queryParameterValues("iss").singleOrNull() != authority.issuer) throw Problem("授权方与发起登录时不一致")
        }
        if ("error" in query.queryParameterNames) throw Problem("未获得授权，已保留原配置")
        return query.queryParameterValues("code").singleOrNull()?.takeIf { it.isNotBlank() && it.length <= 8192 }
            ?: throw Problem("授权回调缺少有效的唯一授权码")
    }
}

@Serializable
internal class McpTokens(
    val issuer: String, val tokenUrl: String, val clientId: String, val resource: String, val scope: String,
    val access: String, val refresh: String?, val expires: Long?, val issued: Long,
) {
    fun needsRefresh(now: Long) = now < issued || expires != null && now >= expires - minOf(60L, (expires - issued) / 5)
}

private suspend fun OpenAI.oauthJson(request: Request, discovery: Boolean = false): JsonObject? {
    var status = 0
    return try {
        perform(request, inspect = { status = it.code }) { body ->
            if (body.source().request(262145)) throw Problem("OAuth 响应超过 256 KiB")
            try { Json.parseToJsonElement(body.string()).jsonObject }
            catch (_: Exception) { throw Problem("OAuth 服务未返回有效的 JSON 对象") }
        }
    } catch (e: Problem) {
        if (discovery && status in listOf(404, 405)) null
        else if (status in 300..399) throw Problem("OAuth 地址发生重定向，请使用正式端点")
        else if (status in 400..499) throw Problem("OAuth 请求被拒绝（$status），请核对客户端、回调和授权范围")
        else throw e
    }
}

private suspend fun OpenAI.metadata(paths: List<HttpUrl>): JsonObject {
    for (path in paths.distinct()) {
        val request = Request.Builder().url(path).header("Accept", "application/json").build()
        oauthJson(request, discovery = true)?.let { return it }
    }
    throw Problem("未发现 OAuth 元数据，请确认服务支持 MCP 授权")
}

internal suspend fun OpenAI.mcpResource(server: McpServer): McpResource {
    val endpoint = server.address()
    if (!endpoint.isHttps || server.headers.isNotEmpty()) throw Problem("请为 OAuth 单独添加没有请求头的 HTTPS 服务")
    var challenge: Map<String?, String> = emptyMap()
    var status = 0
    try {
        perform(Request.Builder().url(endpoint).header("Accept", "text/event-stream").build(),
            probe = true, inspect = { response ->
                status = response.code
                if (status == 401 || status == 403) challenge = response.challenges()
                    .firstOrNull { it.scheme.equals("Bearer", true) }?.authParams.orEmpty()
            }) { Unit }
    } catch (e: Problem) {
        if (status !in listOf(404, 405, 406)) throw e
    }
    val advertised = challenge["resource_metadata"]
    val paths = if (advertised != null) {
        val url = safeEndpoint(advertised, query = true)
        if (url.origin() != endpoint.origin()) throw Problem("资源元数据必须与 MCP 地址同源")
        listOf(url)
    } else listOf(endpoint.wellKnown("oauth-protected-resource", true), endpoint.wellKnown("oauth-protected-resource", false))
    val data = metadata(paths)
    val resource = safeEndpoint(data.string("resource"))
    if (resource != endpoint) throw Problem("OAuth 资源与 MCP 地址不一致")
    val issuers = data.strings("authorization_servers").distinct()
    if (issuers.size !in 1..10) throw Problem("未提供有效的授权方列表")
    issuers.forEach { safeEndpoint(it) }
    val scopes = scopeList(challenge["scope"] ?: data.strings("scopes_supported").joinToString(" "))
    return McpResource(resource.resourceName(), issuers, scopes)
}

internal suspend fun OpenAI.mcpAuthority(resource: McpResource, issuer: String): McpAuthority {
    if (issuer !in resource.issuers) throw Problem("请选择此服务声明的授权方")
    val root = safeEndpoint(issuer)
    val data = metadata(listOf(root.wellKnown("oauth-authorization-server", true),
        root.wellKnown("openid-configuration", true),
        root.newBuilder().addPathSegments(".well-known/openid-configuration").build()))
    if (data.string("issuer") != issuer) throw Problem("OAuth 授权方标识不匹配")
    if ("S256" !in data.strings("code_challenge_methods_supported")) throw Problem("授权方未声明支持 PKCE S256")
    if (data.containsKey("response_types_supported") && "code" !in data.strings("response_types_supported"))
        throw Problem("不支持授权码登录")
    if (data.containsKey("token_endpoint_auth_methods_supported") && "none" !in data.strings("token_endpoint_auth_methods_supported"))
        throw Problem("此授权方不接受无密钥的公共客户端")
    val auth = safeEndpoint(data.string("authorization_endpoint"), true)
    val reserved = setOf("client_id", "redirect_uri", "resource", "scope", "state", "response_type", "code_challenge", "code_challenge_method", "request", "request_uri")
    if (auth.queryParameterNames.any { it in reserved }) throw Problem("授权地址已有冲突参数")
    return McpAuthority(resource, issuer, auth, safeEndpoint(data.string("token_endpoint"), true),
        data.string("registration_endpoint")?.let { safeEndpoint(it, true) },
        data.string("authorization_response_iss_parameter_supported") == "true")
}

internal suspend fun OpenAI.mcpAttempt(authority: McpAuthority, client: String, scopes: String): McpAttempt {
    val scope = scopeList(scopes)
    val id = client.trim().ifEmpty {
        val endpoint = authority.register ?: throw Problem("服务未提供动态注册，请填写已注册的公共客户端 ID")
        val registration = buildJsonObject {
            put("client_name", "NyxChat")
            put("token_endpoint_auth_method", "none")
            putJsonArray("redirect_uris") { add(authority.redirect) }
            putJsonArray("grant_types") { add("authorization_code"); add("refresh_token") }
            putJsonArray("response_types") { add("code") }
            if (scope.isNotBlank()) put("scope", scope)
        }
        val request = Request.Builder().url(endpoint)
            .post(registration.toString().toRequestBody("application/json".toMediaType())).build()
        val registered = oauthJson(request)!!
        if (registered["client_secret"] != null || registered.string("token_endpoint_auth_method")?.let { it != "none" } == true ||
            authority.redirect !in registered.strings("redirect_uris")) throw Problem("动态注册未返回匹配的公共客户端")
        registered.string("client_id").orEmpty()
    }
    if (id.length !in 1..1024 || id.any { it.code !in 33..126 }) throw Problem("OAuth 客户端 ID 无效")
    return McpAttempt(authority, id, scope)
}

internal suspend fun OpenAI.mcpExchange(attempt: McpAttempt, code: String): McpTokens {
    val authority = attempt.authority
    val form = FormBody.Builder().add("grant_type", "authorization_code").add("code", code)
        .add("redirect_uri", authority.redirect).add("code_verifier", attempt.verifier)
    return mcpTokens(form, authority.issuer, authority.token.toString(), attempt.clientId, authority.resource.name, attempt.scope, null)
}

internal suspend fun OpenAI.mcpRefresh(old: McpTokens): McpTokens {
    val refresh = old.refresh ?: throw Problem("MCP 授权已过期，请重新登录")
    val form = FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh)
    return mcpTokens(form, old.issuer, old.tokenUrl, old.clientId, old.resource, old.scope, refresh)
}

private suspend fun OpenAI.mcpTokens(form: FormBody.Builder, issuer: String, tokenUrl: String,
    client: String, resource: String, scope: String, previous: String?): McpTokens {
    val body = form.add("client_id", client).add("resource", resource).build()
    val request = Request.Builder().url(safeEndpoint(tokenUrl, true)).post(body).build()
    val data = oauthJson(request)!!
    val access = data.string("access_token").orEmpty()
    val refresh = data.string("refresh_token") ?: previous
    val duration = data.string("expires_in")?.toLongOrNull()
    if (!data.string("token_type").equals("Bearer", true) || access.length !in 1..16384 ||
        access.any { it.code !in 33..126 } || refresh != null && (refresh.isBlank() || refresh.length > 16384) ||
        data.containsKey("expires_in") && (duration == null || duration !in 1..31536000))
        throw Problem("OAuth 令牌响应无效")
    val now = System.currentTimeMillis() / 1000
    return McpTokens(issuer, tokenUrl, client, resource, scopeList(data.string("scope") ?: scope),
        access, refresh, duration?.let { now + it }, now)
}
