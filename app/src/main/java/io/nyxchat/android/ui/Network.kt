package io.nyxchat.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
fun NetworkSheet(vm: Workspace, close: () -> Unit) {
    val options by vm.options.collectAsState()
    val providers by vm.providers.collectAsState()
    var type by rememberSaveable { mutableStateOf(options.proxyType) }
    var host by rememberSaveable { mutableStateOf(options.proxyHost.orEmpty()) }
    var port by rememberSaveable { mutableStateOf(options.proxyPort?.toString().orEmpty()) }
    var ua by rememberSaveable { mutableStateOf(options.userAgent.orEmpty()) }
    var retry by rememberSaveable { mutableStateOf(options.retryConnect == true) }
    var providerId by rememberSaveable { mutableStateOf<String?>(null) }
    val provider = providers.find { it.id == providerId } ?: providers.firstOrNull()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember(type, host, port, ua, provider, retry) { mutableStateOf("") }
    val next = options.copy(proxyType = type, proxyHost = host.trim().takeIf { type != null },
        proxyPort = port.takeIf { type != null && it.length in 1..5 && it.all { c -> c in '0'..'9' } }?.toIntOrNull(), userAgent = ua.trim().ifBlank { null }, retryConnect = retry)
    Sheet("代理与网络重试", close, accept = {
        try {
            next.checkNetwork()
            vm.app.edit { it.copy(proxyType = next.proxyType, proxyHost = next.proxyHost,
                proxyPort = next.proxyPort, userAgent = next.userAgent, retryConnect = next.retryConnect) }
            close()
        } catch (e: Problem) { result = e.detail }
    }) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(null, "HTTP", "SOCKS5").forEach { id ->
                FilterChip(type == id, { type = id }, { Text(id ?: "跟随系统") }, enabled = !busy)
            }
        }
        if (type != null) {
            Field("主机名或 IP", host) { if (!busy) host = it }
            Field("端口", port) { if (!busy) port = it.trim() }
            Text("仅支持无需认证的代理。请只使用可信代理。", style = MaterialTheme.typography.bodySmall)
        }
        Field("User-Agent，留空使用默认值", ua) { if (!busy) ua = it }
        Toggle("连接失败时重试一次", retry) { if (!busy) retry = it }
        Text("仅重试解析或建连失败的请求。", style = MaterialTheme.typography.bodySmall)
        if (provider != null) {
            Text("连通测试不发送密钥。", style = MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                providers.forEach { p ->
                    FilterChip(p.id == provider.id, { providerId = p.id }, { Text(p.name) }, enabled = !busy)
                }
            }
            OutlinedButton(enabled = !busy, onClick = {
                busy = true
                result = ""
                scope.launch {
                    try {
                        vm.app.api.probe(provider, next)
                        result = "地址可达，未验证模型权限"
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { result = e.explain() }
                    finally { busy = false }
                }
            }) { Text(if (busy) "连接中…" else "测试连接") }
        }
        if (result.isNotEmpty()) Text(result)
    }
}
