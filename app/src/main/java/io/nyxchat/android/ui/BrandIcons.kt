package io.nyxchat.android

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.*

// Match the actual model before considering its display name or the hosting gateway.
private val brands = listOf(
    "nyxai" to R.drawable.nyx,
    "claude|克劳德" to R.drawable.brand_claude,
    "gemini|双子座" to R.drawable.brand_gemini,
    "deepseek|deep-seek|深度求索" to R.drawable.brand_deepseek,
    "qwen|qwq|千问|通义|dashscope" to R.drawable.brand_qwen,
    "glm|zhipu|智谱|bigmodel|z[.]ai" to R.drawable.brand_zhipu,
    "minimax|海螺" to R.drawable.brand_minimax,
    "kimi|moonshot|月之暗面" to R.drawable.brand_kimi,
    "doubao|豆包|火山|volces" to R.drawable.brand_doubao,
    "hunyuan|混元" to R.drawable.brand_hunyuan,
    "wenxin|ernie|文心" to R.drawable.brand_wenxin,
    "stepfun|step-|阶跃" to R.drawable.brand_stepfun,
    "gpt|(^|[^a-z0-9])o[1-9]($|[^a-z0-9])|dall-e|codex|whisper" to R.drawable.brand_openai,
    "gemma" to R.drawable.brand_gemma,
    "llama|meta-ai" to R.drawable.brand_meta,
    "mistral|mixtral|codestral" to R.drawable.brand_mistral,
    "grok|x[.]ai" to R.drawable.brand_grok,
    "perplexity|sonar" to R.drawable.brand_perplexity,
    "siliconflow|siliconcloud|硅基" to R.drawable.brand_siliconcloud,
    "openrouter" to R.drawable.brand_openrouter,
    "anthropic" to R.drawable.brand_anthropic,
    "google|vertex|谷歌" to R.drawable.brand_google,
    "openai|azure" to R.drawable.brand_openai,
).map { (pattern, icon) -> Regex(pattern, RegexOption.IGNORE_CASE) to icon }

internal fun brandIcon(name: String): Int? = brands.firstOrNull { it.first.containsMatchIn(name) }?.second

private val Provider.iconKey get() = if (managedNyx) NYX_PREFIX else id
private val NyxApp.iconPreferences get() = getSharedPreferences("provider-icons", 0)
private val NyxApp.iconDir get() = File(noBackupFilesDir, "provider-icons")

private fun NyxApp.replaceIcon(id: String, file: String?) {
    val old = iconPreferences.getString(id, null)
    iconPreferences.edit { putString(id, file) }
    if (old != null && old != file) File(iconDir, old).delete()
}

internal fun NyxApp.resetProviderIcon(provider: Provider) = replaceIcon(provider.iconKey, null)

@Composable
internal fun BrandImage(icon: Int?, name: String, size: Dp, custom: File? = null) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.29f))
        .background(if (icon == null) scheme.primaryContainer else Color.White), contentAlignment = Alignment.Center) {
        when {
            custom != null -> AsyncImage(custom, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            icon != null -> Image(painterResource(icon), null, Modifier.fillMaxSize(if (icon == R.drawable.nyx) 1f else 0.72f))
            else -> Text(nameInitial(name), color = scheme.onPrimaryContainer, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
internal fun ProviderBadge(provider: Provider, size: Dp = 40.dp, useCustom: Boolean = true) {
    val app = LocalContext.current.applicationContext as NyxApp
    val id = provider.iconKey
    val store = app.iconPreferences
    var custom by remember(id) { mutableStateOf(store.getString(id, null)) }
    if (useCustom) DisposableEffect(id) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == id) custom = prefs.getString(id, null)
        }
        store.registerOnSharedPreferenceChangeListener(listener)
        custom = store.getString(id, null)
        onDispose { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val icon = remember(provider.name, provider.base, provider.protocol) {
        brandIcon(provider.name) ?: brandIcon(provider.base) ?: brandIcon(provider.protocol.label) ?: when (provider.protocol) {
            Protocol.CHAT, Protocol.RESPONSES, Protocol.CHATGPT -> R.drawable.brand_openai
            Protocol.CLAUDE -> R.drawable.brand_claude
            else -> R.drawable.brand_gemini
        }
    }
    BrandImage(icon, provider.name, size, custom?.takeIf { useCustom }?.let { File(app.iconDir, it) })
}

@Composable
internal fun ModelBadge(remote: String, alias: String, provider: Provider, size: Dp = 26.dp) {
    val icon = remember(remote, alias) { brandIcon(remote) ?: brandIcon(alias) }
    if (icon != null) BrandImage(icon, remote, size) else ProviderBadge(provider, size)
}

@Composable
internal fun ProviderIconEditor(vm: Workspace, provider: Provider) {
    val scope = rememberCoroutineScope()
    val app = vm.app
    var loading by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == "content") scope.launch {
            loading = true
            try {
                val file = withContext(Dispatchers.IO) { Pictures(app, app.iconDir).import(uri) }
                app.replaceIcon(provider.iconKey, file)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { app.report(e.explain()) }
            finally { loading = false }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        ProviderBadge(provider)
        TextButton({
            runCatching { pick.launch(arrayOf("image/*")) }.onFailure { app.report("无法打开相册") }
        }, enabled = !loading) { Text("更换图标") }
        TextButton({ app.replaceIcon(provider.iconKey, null) }, enabled = !loading) { Text("恢复默认") }
    }
}
