package io.nyxchat.android

import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.*
import java.io.IOException

internal const val OPENAI_ISSUER = "https://auth.openai.com"
internal const val GPT_RESOURCE = "https://api.openai.com/v1"
private const val DYNAMIC = "dynamic_agent_client"

internal class ChatGptAttempt(val redirect: String, private val existing: String?) {
    val state = oauthNonce()
    val verifier = oauthNonce()
    val nonce = oauthNonce()

    fun authorization(host: String, hint: String?) = "$OPENAI_ISSUER/api/accounts/authorize".toHttpUrl()
        .newBuilder().apply {
            addQueryParameter("client_id", existing ?: DYNAMIC)
            if (existing == null) addQueryParameter("agent_name_hint", "NyxChat")
            else if (hint != null) addQueryParameter("id_token_hint", hint)
            addQueryParameter("ext_agent_host_id", host)
            addQueryParameter("response_type", "code")
            addQueryParameter("redirect_uri", redirect)
            addQueryParameter("resource", GPT_RESOURCE)
            addQueryParameter("scope", "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct")
            addQueryParameter("state", state)
            addQueryParameter("nonce", nonce)
            addQueryParameter("code_challenge_method", "S256")
            addQueryParameter("code_challenge", s256(verifier))
        }.build().toString()

    fun callback(target: String): Pair<String, String>? {
        if (!target.startsWith("/auth/callback?") || '#' in target) return null
        val url = (redirect + "?" + target.substringAfter('?')).toHttpUrlOrNull() ?: return null
        if (url.queryParameterValues("state").singleOrNull() != state) return null
        if ("error" in url.queryParameterNames) throw Problem("ChatGPT 未授权，已取消连接")
        val code = url.queryParameterValues("code").singleOrNull()
        val client = if ("client_id" in url.queryParameterNames)
            url.queryParameterValues("client_id").singleOrNull() else existing
        if (code.isNullOrBlank() || client.isNullOrBlank() || client == DYNAMIC ||
            (existing != null && client != existing)) throw Problem("ChatGPT 授权回调无效，请重新登录")
        return client to code
    }
}

// Only the browser on this device can reach this short-lived listener. Never echo query strings.
private fun Socket.readCallback(port: Int): String? {
    soTimeout = 1500
    val input = getInputStream().buffered()
    val header = StringBuilder()
    val start = System.nanoTime()
    while (!header.endsWith("\r\n\r\n")) {
        if (header.length >= 16384 || System.nanoTime() - start > 3_000_000_000L) return null
        val b = input.read()
        if (b < 0) return null
        header.append(b.toChar())
    }
    val lines = header.lines()
    val words = lines.first().split(' ')
    if (words.size != 3 || words.first() != "GET" || !words.last().startsWith("HTTP/1.")) return null
    val host = lines.drop(1).singleOrNull { it.startsWith("Host:", ignoreCase = true) }
    return words[1].takeIf { host?.substringAfter(':')?.trim() == "127.0.0.1:$port" }
}

internal suspend fun <T> browserGrant(host: String, client: String?, hint: String?,
    launchBrowser: suspend (String) -> Unit, exchange: suspend (ChatGptAttempt, String, String) -> T,
): T = withContext(Dispatchers.IO) {
    val (attempt, result) = ServerSocket().use { listener ->
        listener.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        listener.soTimeout = 400
        val port = listener.localPort
        val pending = ChatGptAttempt("http://127.0.0.1:$port/auth/callback", client)
        launchBrowser(pending.authorization(host, hint))
        val start = System.nanoTime()
        var answer: Pair<String, String>? = null
        while (answer == null) {
            ensureActive()
            if (System.nanoTime() - start > 300_000_000_000L) throw Problem("ChatGPT 登录超时，请重试")
            val socket = try { listener.accept() } catch (_: SocketTimeoutException) { continue }
            socket.use {
                val target = try { it.readCallback(port) } catch (_: IOException) { null }
                try {
                    answer = target?.let(pending::callback)
                } finally {
                    val status = if (answer == null) "400 Bad Request" else "200 OK"
                    val reply = "HTTP/1.1 $status\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n" +
                        "Content-Type: text/plain; charset=UTF-8\r\nConnection: close\r\n\r\n请返回 NyxChat 查看登录结果。"
                    try { it.getOutputStream().write(reply.toByteArray()) } catch (_: IOException) { }
                }
            }
        }
        pending to checkNotNull(answer)
    }
    ensureActive()
    exchange(attempt, result.first, result.second)
}
