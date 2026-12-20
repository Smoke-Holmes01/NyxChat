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

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.PasswordVisualTransformation
import java.io.ByteArrayOutputStream

@Composable
fun ImportProvider(vm: Workspace) {
    val scope = rememberCoroutineScope()
    val app = vm.app
    var open by remember { mutableStateOf(false) }
    var scanner by remember { mutableStateOf(false) }
    var raw by remember { mutableStateOf("") }
    var card by remember { mutableStateOf<ProviderCard?>(null) }
    var include by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun parse(read: () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val data = withContext(Dispatchers.IO) { decodeProviderCard(read()) }
                raw = ""
                include = false
                open = false
                card = data
            } catch (e: Exception) {
                app.report((e as? Problem)?.detail ?: "无法读取服务配置，请检查文件")
            } finally { busy = false }
        }
    }
    val album = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == "content") parse { readProviderImage(app, uri) }
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == "content") parse {
            val bytes = ByteArrayOutputStream()
            app.contentResolver.openInputStream(uri)?.use { stream ->
                val chunk = ByteArray(8192)
                while (true) {
                    val size = stream.read(chunk)
                    if (size < 0) break
                    if (bytes.size() + size > 256 * 1024) throw Problem("配置超过 256 KiB")
                    bytes.write(chunk, 0, size)
                }
            } ?: throw Problem("未能打开配置文件")
            bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) scanner = true else app.report("相机未授权，可以从相册读取二维码")
    }
    TextButton({ open = true }) { Text("导入") }
    if (open && !scanner) Sheet("导入服务商", { open = false; raw = "" }) {
        Text("支持 NyxChat 服务商二维码或 JSON 文件。导入前会展示地址和模型，不会自动连接。")
        OutlinedButton({
            if (app.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                scanner = true else permission.launch(Manifest.permission.CAMERA)
        }, Modifier.fillMaxWidth(), enabled = !busy) { Text("扫描二维码") }
        OutlinedButton({ album.launch(arrayOf("image/*")) }, Modifier.fillMaxWidth(), enabled = !busy) { Text("从相册识别") }
        OutlinedButton({ file.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), enabled = !busy) { Text("选择 JSON 文件") }
        OutlinedTextField(raw, { if (it.length <= 262144) raw = it }, label = { Text("粘贴配置") },
            visualTransformation = PasswordVisualTransformation(), maxLines = 3)
        Button({ val value = raw; parse { value } }, enabled = raw.isNotBlank() && !busy) { Text("预览配置") }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if (scanner) ProviderScanner({ scanner = false }) { text -> scanner = false; parse { text } }
    card?.let { config ->
        Sheet("确认导入服务商", { if (!busy) card = null }, "新建并停用", {
            if (!busy) {
                busy = true
                val importKey = include
                scope.launch {
                    try {
                        val added = withContext(Dispatchers.IO) { app.db.importCard(config, importKey) }
                        card = null
                        vm.openProvider(added.id)
                        app.report("已新建服务商，请检查地址和密钥后手动启用")
                    } catch (_: Exception) { app.report("导入失败，未覆盖已有配置") }
                    finally { busy = false }
                }
            }
        }) {
            Text(config.name, style = MaterialTheme.typography.titleMedium)
            Text(config.protocol.label)
            Text("服务地址 · ${config.base}")
            Text("聊天路径 · ${config.chatPath}")
            Text("模型列表 · ${config.modelsPath}")
            Text("模型 ${config.models.size} 个")
            if (config.models.isNotEmpty()) Text(config.models.take(12).joinToString { it.remote } +
                if (config.models.size > 12) "…" else "")
            if (config.apiKey != null) Toggle("导入配置内附带的密钥", include) { include = it }
            Text("只导入可信来源。会创建独立配置，保留原服务商和默认模型。", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
fun ExportProvider(vm: Workspace, saved: Provider, models: List<Model>, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val app = vm.app
    var shareModels by remember { mutableStateOf(true) }
    val card = remember(saved, models, shareModels) { saved.card(if (shareModels) models else emptyList()) }
    val raw = remember(card) { runCatching { card.encode() }.getOrNull() }
    var qr by remember(raw) { mutableStateOf<Bitmap?>(null) }
    var error by remember(raw) { mutableStateOf<String?>(null) }
    var output by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val text = output
        output = null
        if (uri != null && text != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(text.toByteArray()) } }.isSuccess
            }
            app.report(if (ok) "配置已保存" else "保存失败")
        }
    }
    LaunchedEffect(raw) {
        if (raw != null) try { qr = withContext(Dispatchers.Default) { providerQr(raw) } }
        catch (e: Exception) { error = (e as? Problem)?.detail ?: "二维码生成失败，请导出文件" }
        else error = "配置过大或字段格式无效，请核对已保存的配置"
    }
    Sheet("分享已保存的配置", close) {
        Text("不会导出密钥、请求头、余额设置或聊天记录。请确认地址和接口路径中没有私人信息。")
        if (saved.protocol == Protocol.VERTEX) Text("配置包含 Google Cloud 项目与区域，接收方需要自行导入服务账号。")
        Text(saved.name + " · " + saved.base)
        Text(saved.chatPath + " · " + saved.modelsPath)
        Toggle("包含模型配置（${models.size}）", shareModels) { shareModels = it }
        qr?.let { Image(it.asImageBitmap(), "服务商配置二维码", Modifier.fillMaxWidth().aspectRatio(1f)) }
        error?.let { Text(it) }
        if (raw != null) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton({ if (copyText(app, raw)) app.report("配置已复制") }) { Text("复制 JSON") }
            OutlinedButton({ output = raw; save.launch("NyxChat-provider.json") }) { Text("保存文件") }
        }
    }
}
