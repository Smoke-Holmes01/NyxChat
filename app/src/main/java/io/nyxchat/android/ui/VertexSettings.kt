package io.nyxchat.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.*

internal data class VertexForm(
    val project: String = "",
    val region: String = "global",
    val imported: ImportedAccount? = null,
) {
    fun configure(provider: Provider, clear: Boolean): Provider {
        val base = VertexLocation(project, region).base()
        val sealed = if (clear) "" else imported?.encrypted ?: provider.encryptedKey
        if (provider.enabled && sealed.isEmpty()) throw Problem("请先导入服务账号，或关闭「启用服务商」")
        return provider.copy(base = base, encryptedKey = sealed)
    }

    companion object {
        fun from(provider: Provider): VertexForm {
            if (provider.protocol != Protocol.VERTEX || provider.base.isBlank()) return VertexForm()
            val location = provider.vertexLocation()
            return VertexForm(location.project, location.region)
        }
    }
}

@Composable
internal fun VertexSettings(
    app: NyxApp, provider: Provider, form: VertexForm, clear: Boolean,
    update: (VertexForm, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var reading by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<ImportedAccount?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !reading) scope.launch {
            reading = true
            try {
                if (uri.scheme != "content") throw Problem("请使用系统文件选择器打开 JSON")
                review = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.use { it.readServiceAccount(provider.id) }
                        ?: throw Problem("无法读取服务账号文件")
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { app.report(if (e is Problem) e.detail else "读取失败，请检查文件和授权") }
            finally { reading = false }
        }
    }
    Panel {
        Text("Google Cloud 项目", style = MaterialTheme.typography.titleSmall)
        Field("项目 ID 或编号", form.project) { update(form.copy(project = it.trim()), clear) }
        Field("区域，例如 global 或 us-central1", form.region) {
            update(form.copy(region = it.trim().lowercase()), clear)
        }
        Text("请先启用 Vertex AI API。模型目录列出 Google 发布的 Gemini 模型，实际可用性取决于区域及项目权限，也可以手动填写模型 ID。",
            style = MaterialTheme.typography.bodySmall)
    }
    Panel {
        Text("服务账号", style = MaterialTheme.typography.titleSmall)
        Text(when {
            clear -> "保存后清除本机凭据"
            form.imported != null -> "待保存 · " + form.imported.email
            provider.encryptedKey.isNotEmpty() -> "已加密保存在本机"
            else -> "尚未导入"
        })
        Text("仅使用你管理的专用低权限账号。长期私钥泄露会影响云项目和费用。导入后请妥善保管原文件。配置分享包含项目与区域，分享和备份均不含私钥。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton({
            launcher.launch(arrayOf("application/json", "text/*", "application/octet-stream"))
        }, enabled = !reading, modifier = Modifier.fillMaxWidth()) {
            Text(if (reading) "正在检查文件…" else "导入服务账号 JSON")
        }
        if (provider.encryptedKey.isNotEmpty()) Toggle("清除服务账号并停用", clear) {
            update(form.copy(imported = null), it)
        }
    }
    review?.let { data ->
        Sheet("核对服务账号", { review = null }, "使用此账号", {
            update(form.copy(project = form.project.ifBlank { data.project }, imported = data), false)
            review = null
        }) {
            Text(data.email)
            Text("账号所属项目 · " + data.project)
            Text("请求使用项目 · " + form.project.ifBlank { data.project })
            Text("将使用该账号签名，向 Google 换取 cloud-platform 范围的短期令牌，用于所选项目。请确认账号和项目均正确，使用模型可能产生费用。")
        }
    }
}
