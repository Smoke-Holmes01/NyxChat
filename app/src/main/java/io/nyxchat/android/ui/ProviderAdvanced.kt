package io.nyxchat.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.*

import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation

@Composable
fun ProviderAdvanced(vm: Workspace, saved: Provider) = key(saved) {
    val app = vm.app
    val scope = rememberCoroutineScope()
    var headers by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var path by remember { mutableStateOf(saved.balancePath.orEmpty()) }
    var field by remember { mutableStateOf(saved.balanceField.orEmpty()) }
    var unit by remember { mutableStateOf(saved.balanceUnit.orEmpty()) }
    var result by remember { mutableStateOf("") }
    fun save(edit: (Provider) -> Provider) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val updated = edit(saved)
                    app.db.runInTransaction {
                        if (vm.dao.provider(saved.id) != saved) throw Problem("服务商已变更，请重新操作")
                        vm.dao.put(updated)
                    }
                }
                headers = false
                app.report("已保存高级设置")
            } catch (e: Exception) { app.report(e.explain()) }
            finally { busy = false }
        }
    }
    Text(saved.base, style = MaterialTheme.typography.bodySmall)
    SettingRowCard(
        icon = NyxIcons.Plus, iconTint = MaterialTheme.colorScheme.primary,
        iconBg = MaterialTheme.colorScheme.primaryContainer,
        title = "自定义请求头",
        subtitle = if (saved.sealedHeaders == null) "为接口请求附加自定义字段" else "已加密保存 · 点此修改",
        onClick = { headers = true },
    )
    if (headers) {
        var raw by remember { mutableStateOf("") }
        var visible by remember { mutableStateOf(false) }
        var loaded by remember { mutableStateOf(saved.sealedHeaders == null) }
        var clear by remember { mutableStateOf(false) }
        LaunchedEffect(saved) {
            try {
                raw = withContext(Dispatchers.IO) { saved.headersText() }
                loaded = true
            } catch (_: Exception) { app.report("无法读取请求头，请清除后重新填写") }
        }
        Sheet("自定义请求头", { headers = false }, "保存", {
            if (loaded || clear) {
                val value = if (clear) "" else raw.trim()
                if (value.isEmpty() && !clear && saved.sealedHeaders != null) app.report("请勾选清除已保存的请求头")
                else save { it.withHeaders(value) }
            }
        }) {
            Text("填写 JSON 对象，例如 {\"X-Project\":\"demo\"}。认证密钥请用基础设置中的专用输入框。")
            OutlinedTextField(raw, { if (it.length <= 12000) raw = it },
                visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                label = { Text("请求头 JSON") }, minLines = 3, maxLines = 8, enabled = loaded && !clear)
            Toggle("显示内容", visible) { visible = it }
            if (saved.sealedHeaders != null) Toggle("清除已保存的请求头", clear) { clear = it }
            Text("应用于该服务商的全部请求。完整备份含明文请求头。", style = MaterialTheme.typography.bodySmall)
        }
    }
    Panel {
        Text("余额查询", style = MaterialTheme.typography.titleMedium)
        Text("GET 请求带密钥和请求头。字段用点分隔，数组从 0 开始。", style = MaterialTheme.typography.bodySmall)
        Field("相对路径", path) { path = it; result = "" }
        Field("数值字段", field) { field = it; result = "" }
        Field("单位（选填）", unit) { unit = it; result = "" }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton({
                path = deepSeek.balancePath!!
                field = deepSeek.balanceField!!
                unit = ""
                result = ""
            }) { Text("填入 DeepSeek 示例") }
            TextButton({ path = ""; field = ""; unit = ""; result = "" }) { Text("清空") }
        }
        val draft = saved.copy(balancePath = path.trim().ifEmpty { null },
            balanceField = field.trim().ifEmpty { null }, balanceUnit = unit.trim().ifEmpty { null })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ save { draft.also { it.checkBalance() } } }, enabled = !busy) { Text("保存设置") }
            Button({
                busy = true
                result = "正在查询…"
                scope.launch {
                    try {
                        val value = withContext(Dispatchers.IO) { app.api.balance(draft) }
                        result = "当前余额 · $value"
                    } catch (e: Exception) { result = e.explain() }
                    finally { busy = false }
                }
            }, enabled = !busy && path.isNotBlank()) { Text("查询余额") }
        }
        if (result.isNotEmpty()) Text(result, style = MaterialTheme.typography.titleSmall)
    }
}
