package io.nyxchat.android

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

@Composable
internal fun ManagePlan(vm: Workspace, active: Boolean = false) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (active) "Using ChatGPT plan" else "ChatGPT 套餐与限额",
            Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
        TextButton(onClick = {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, "https://chatgpt.com/settings/usage".toUri())
                    .addCategory(Intent.CATEGORY_BROWSABLE))
            } catch (_: Exception) { vm.app.report("无法打开浏览器") }
        }) { Text("Manage usage") }
    }
}

@Composable
internal fun ChatGptConnect(vm: Workspace, provider: Provider? = null) {
    val context = LocalContext.current
    var show by remember { mutableStateOf(false) }
    OutlinedButton({ show = true }, Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Text(if (provider == null) "添加 ChatGPT 账号" else "登录或重新授权")
    }
    if (!show) return
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf("") }
    var waiting by remember { mutableStateOf(false) }
    Sheet("连接 ChatGPT", { show = false }) {
        Text("适用于符合条件的 Plus 或 Pro 账号。授权后，使用此账号的请求会消耗 ChatGPT 套餐用量或积分。")
        Text("使用系统浏览器完成授权，再返回 NyxChat。授权仅加密保存在本机，备份不包含登录信息。")
        ManagePlan(vm)
        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        if (waiting) Text("正在等待浏览器授权，关闭此窗口可取消。") else {
            Button(onClick = {
                waiting = true
                error = ""
                scope.launch {
                    try {
                        val saved = vm.app.chatGpt.signIn(provider) { url ->
                            withContext(Dispatchers.Main) {
                                context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())
                                    .addCategory(Intent.CATEGORY_BROWSABLE))
                            }
                        }
                        vm.providers.first { list -> list.any { it.id == saved.id } }
                        if (provider == null) vm.openProvider(saved.id)
                        show = false
                        vm.app.report("已连接 ${saved.name}，请从模型列表选择模型")
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = e.explain() }
                    finally { waiting = false }
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("Continue with ChatGPT") }
        }
    }
}

@Composable
internal fun ChatGptAccountPanel(vm: Workspace, provider: Provider, browse: () -> Unit) {
    val profile by remember(provider.id) {
        vm.dao.watchChatGpt(provider.id).map { login ->
            withContext(Dispatchers.IO) { runCatching { login?.profile() }.getOrNull() }
        }
    }.collectAsState(null)
    val usage by remember(provider.name) {
        vm.dao.usage().map { rows -> rows.filter { it.source.startsWith(provider.name + " · ") } }
    }.collectAsState(emptyList())
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    Panel {
        Text(provider.name, style = MaterialTheme.typography.titleMedium)
        profile?.email?.let { Text(it) }
        Text(when {
            profile?.connected != true -> "尚未授权使用套餐"
            profile?.paused == true -> "达到用量限制，已暂停请求"
            !provider.enabled -> "账号已连接，服务商已停用"
            else -> "账号已连接"
        })
        Text("本机记录 · ${usage.size} 次请求", style = MaterialTheme.typography.labelLarge)
        Text(usage.totals(), style = MaterialTheme.typography.bodySmall)
        ManagePlan(vm)
        if (profile?.paused == true) {
            Button(onClick = {
                scope.launch {
                    try { vm.app.chatGpt.resume(provider.id) }
                    catch (e: Exception) { vm.app.report(e.explain()) }
                }
            }) { Text("恢复请求") }
        } else if (profile?.connected == true) {
            Button(onClick = browse, modifier = Modifier.fillMaxWidth()) { Text("获取可用模型") }
        }
        ChatGptConnect(vm, provider)
        if (profile?.connected == true) TextButton(onClick = { confirm = true }) { Text("退出登录") }
    }
    if (confirm) Sheet("退出 ${provider.name}？", { confirm = false }, "退出", {
        confirm = false
        vm.app.disconnectChatGpt(provider.id)
    }) {
        Text("停止此账号的请求并尝试撤销授权，保留账号标识和已有模型，方便稍后登录。")
    }
}
