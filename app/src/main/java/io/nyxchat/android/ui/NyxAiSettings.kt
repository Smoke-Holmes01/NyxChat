package io.nyxchat.android

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
internal fun NyxAiSettings(vm: Workspace) {
    val client = vm.app.nyxAi
    var account by remember { mutableStateOf(client.account) }
    var show by remember { mutableStateOf(false) }
    FilledTonalButton({ show = true }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("nyxai")) {
        Text(account?.let { "NyxAI · $it" } ?: "NyxAI · 登录或注册")
    }
    if (!show) return
    val scope = rememberCoroutineScope()
    var register by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    val models by vm.models.collectAsState()
    val available = models.filter { it.provider.startsWith(NYX_PREFIX) }
    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        error = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.explain() }
            finally { account = client.account; busy = false }
        }
    }
    suspend fun sync() {
        val count = client.refresh()
        message = if (count == 0) "暂无可用模型，请在管理员启用后刷新" else "已同步 $count 个模型"
    }
    Sheet("NyxAI", { if (!busy) show = false }) {
        if (account == null) {
            Text("消息和附件将通过 NyxAI 转发给模型服务商。")
            Field("用户名", name) { name = it }
            OutlinedTextField(pass, { pass = it }, label = { Text("密码") }, modifier = Modifier.fillMaxWidth(),
                singleLine = true, visualTransformation = PasswordVisualTransformation())
            if (register) Text("用户名不能重复。请记住你的用户名和密码。", style = MaterialTheme.typography.bodySmall)
            Button({
                run {
                    val changed = client.login(name, pass, register)
                    account = client.account
                    pass = ""
                    try { sync() } finally { if (changed) vm.newChat() }
                }
            }, Modifier.fillMaxWidth().testTag("nyxai-submit"), enabled = !busy && name.isNotBlank() && pass.isNotEmpty()) {
                Text(if (register) "注册并登录" else "登录")
            }
            TextButton({ register = !register; error = "" }, enabled = !busy) {
                Text(if (register) "已有账号，去登录" else "没有账号？注册")
            }
        } else {
            Text("已登录 · $account")
            Text("退出后保留本地聊天记录。", style = MaterialTheme.typography.bodySmall)
            Button({ run { sync() } }, Modifier.fillMaxWidth(), enabled = !busy) { Text("刷新模型") }
            if (available.isEmpty() && !busy && message.isBlank()) Text("暂无可用模型")
            available.take(6).forEach { Text(it.label(),style = MaterialTheme.typography.bodyMedium) }
            if (available.size > 6) Text("共 ${available.size} 个模型，可在聊天页切换")
            TextButton({ run {
                val ok = client.logout()
                if (!ok) error = "已在本机退出，服务端登录状态撤销未确认"
            } }, enabled = !busy) { Text("退出登录") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotBlank()) Text(message)
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
internal fun RefreshNyxModels(vm: Workspace) {
    LaunchedEffect(vm) {
        if (vm.app.nyxAi.account != null) {
            try { vm.app.nyxAi.refresh() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { vm.app.report(e.explain()) }
        }
    }
}
