package io.nyxchat.android

import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*

@Composable
internal fun McpLoginSheet(vm: Workspace, owner: String, server: McpServer, close: () -> Unit) {
    val app = vm.app
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var resource by remember { mutableStateOf<McpResource?>(null) }
    var authority by remember { mutableStateOf<McpAuthority?>(null) }
    var client by remember { mutableStateOf("") }
    var scopes by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun runStep(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.explain() }
            finally { busy = false }
        }
    }
    val source = resource
    val provider = authority
    val action = when {
        busy -> "连接中…"
        source == null -> "查找授权方"
        provider == null -> ""
        client.isBlank() -> "注册并登录"
        else -> "浏览器登录"
    }
    Sheet("OAuth · ${server.name}", close, action, if (action.isEmpty()) null else ({
        when {
            source == null -> runStep {
                val result = app.api.mcpResource(server)
                resource = result
                scopes = result.scopes
            }
            provider != null -> runStep {
                val attempt = app.api.mcpAttempt(provider, client, scopes)
                app.mcpSignIn.start(owner, server, attempt) { url ->
                    context.startActivity(Intent(Intent.ACTION_VIEW, url.toString().toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
                }
                close()
            }
        }
    })) {
        Text("MCP 服务", style = MaterialTheme.typography.labelMedium)
        SelectionContainer { Text(server.url) }
        when {
            source == null -> Text("将先向这台服务器查询授权信息。只连接你信任的服务。授权成功后会清空原工具列表，请重新获取并逐项启用。")
            provider == null -> {
                Text("选择授权方以读取登录配置。请核对域名。")
                source.issuers.forEach { issuer ->
                    OutlinedButton({ runStep {
                        val next = app.api.mcpAuthority(source, issuer)
                        client = try { app.mcpAccounts.clientFor(owner, server, issuer) }
                            catch (_: Problem) { "" }
                        authority = next
                    } },
                        enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(issuer) }
                }
            }
            else -> {
                Text("授权方", style = MaterialTheme.typography.labelMedium)
                SelectionContainer { Text(provider.issuer) }
                Text("浏览器 · " + provider.authorize.host)
                Text("令牌服务 · " + provider.token.host)
                if (provider.register != null && client.isBlank()) Text("动态注册 · " + provider.register.host)
                Text("回调地址", style = MaterialTheme.typography.labelMedium)
                SelectionContainer { Text(provider.redirect, style = MaterialTheme.typography.bodySmall) }
                TextButton({ copyText(app, provider.redirect) }) { Text("复制回调地址") }
                Field("公共客户端 ID", client) { if (!busy) client = it.take(1024) }
                Text(if (provider.register == null) "请先在授权方登记上面的回调地址，填写对应 ID。"
                    else "已注册可直接填写 ID，留空会向授权方注册 NyxChat 公共客户端。", style = MaterialTheme.typography.bodySmall)
                Field("权限范围（空格分隔）", scopes) { if (!busy) scopes = it.take(2048) }
                Text("请核对授权方和所需权限。登录使用外部浏览器，五分钟内有效。令牌仅在本机加密保存，不写入备份。")
                if (source.issuers.size > 1) TextButton({ authority = null; client = "" }, enabled = !busy) { Text("更换授权方") }
            }
        }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
    }
}
