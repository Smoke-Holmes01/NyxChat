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
import androidx.compose.animation.core.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.*
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage

@Composable
internal fun readingFont(app: NyxApp, face: String?, revision: Int = 0): FontFamily? {
    return when (face) {
        "sans" -> FontFamily.SansSerif
        "serif" -> FontFamily.Serif
        "mono" -> FontFamily.Monospace
        "local" -> produceState<FontFamily?>(null, revision) {
            value = withContext(Dispatchers.IO) {
                runCatching { LocalFont(app.noBackupFilesDir).read()?.let { FontFamily(it) } }.getOrNull()
            }
        }.value
        else -> null
    }
}

@Composable
internal fun ChatBackdrop(owner: Assistant, pictures: Pictures) {
    val opacity = (owner.opacity ?: 30).coerceIn(0, 100) / 100f
    if (opacity == 0f) return
    if (owner.animated == true) {
        val palette = MaterialTheme.colorScheme
        val motion = rememberInfiniteTransition(label = "聊天背景")
        val phase by motion.animateFloat(0f, 1f,
            infiniteRepeatable(tween(15000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "色彩位置")
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.linearGradient(listOf(palette.primaryContainer, palette.tertiaryContainer, palette.secondaryContainer),
                Offset(size.width * phase, 0f), Offset(size.width * (1 - phase), size.height)), alpha = opacity)
        }
    } else owner.wallpaper?.let {
        WallpaperImage(owner, pictures, opacity)
    }
}

@Composable
private fun <T> Choices(values: List<Pair<T, String>>, selected: T, change: (T) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        values.forEach { (value, label) ->
            FilterChip(selected == value, { change(value) }, { Text(label) })
        }
    }
}

@Composable
private fun Percentage(label: String, current: Int, save: (Int) -> Unit) {
    var progress by remember(current) { mutableFloatStateOf(current.toFloat()) }
    Text("$label · ${progress.toInt()}%")
    NyxSlider(progress, { progress = it }, valueRange = 0f..100f, steps = 19, onValueChangeFinished = { save(progress.toInt()) })
}

@Composable
internal fun ReadingSettings(vm: Workspace, o: Options) {
    val app = vm.app
    var busy by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    val owners by vm.assistants.collectAsState()
    var chosen by rememberSaveable { mutableStateOf(vm.initial.assistant) }
    fun runImport(action: suspend () -> Unit) {
        busy = true
        vm.viewModelScope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { app.report((e as? Problem)?.detail ?: "文件读取失败，请核对格式和访问权限") }
            finally { busy = false }
        }
    }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val id = target
        if (uri != null) runImport { app.importDecoration(uri, id) }
    }
    fun pick(owner: String?) {
        target = owner
        runCatching { photo.launch("image/*") }.onFailure { app.report("找不到图片选择器") }
    }
    val font = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runImport {
            withContext(Dispatchers.IO) {
                val input = app.contentResolver.openInputStream(uri) ?: throw Problem("无法读取字体")
                input.use { LocalFont(app.noBackupFilesDir).import(it) }
            }
            revision++
            app.edit { it.copy(fontFace = "local") }
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    Panel {
        SectionTitle("消息字体")
        val imported by produceState(false, revision) {
            value = withContext(Dispatchers.IO) { LocalFont(app.noBackupFilesDir).file.isFile }
        }
        val faces = listOf(null to "默认", "sans" to "无衬线", "serif" to "衬线", "mono" to "等宽")
        Choices(if (imported) faces + ("local" to "本地") else faces, o.fontFace) { face -> app.edit { it.copy(fontFace = face) } }
        Text("你好，NyxChat 123", fontFamily = readingFont(app, o.fontFace, revision))
        TextButton({
            runCatching { font.launch(arrayOf("*/*")) }.onFailure { app.report("找不到文件选择器") }
        }, enabled = !busy) { Text(if (imported) "替换本地字体" else "导入本地字体") }
        Text("TTF / OTF / TTC · ≤ 32 MiB · 仅本机", style = MaterialTheme.typography.bodySmall)
    }
    val owner = owners.find { it.id == chosen } ?: owners.firstOrNull()
    if (owner != null) key(owner.id) {
        fun change(transform: (Assistant) -> Assistant) = vm.engine.run {
            vm.dao.assistant(owner.id)?.let { vm.dao.put(transform(it)) }
        }
        var preview by remember(owner.wallpaper) { mutableStateOf(false) }
        if (preview && owner.wallpaper != null) WallpaperPreview(owner.copy(animated = false), app.pictures, { preview = false }) { saved ->
            change { current ->
                if (current.wallpaper != saved.wallpaper) throw Problem("背景已更换，请重新调整")
                current.copy(wallpaperX = saved.wallpaperX, wallpaperY = saved.wallpaperY, wallpaperZoom = saved.wallpaperZoom,
                    wallpaperFit = saved.wallpaperFit, animated = false, opacity = saved.opacity)
            }
        }
        Panel {
            SectionTitle("助手背景")
            Choices(owners.map { it.id to it.name }, owner.id) { chosen = it }
            if (owner.wallpaper != null && owner.animated != true) {
                Box(Modifier.fillMaxWidth().height(220.dp).clickable { preview = true }) {
                    AsyncImage(app.pictures.file(owner.wallpaper), "预览壁纸", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    FilledTonalButton({ preview = true }, Modifier.align(Alignment.BottomEnd)) { Text("预览与调整") }
                }
            } else if (owner.animated == true) Box(Modifier.fillMaxWidth().height(116.dp)) { ChatBackdrop(owner, app.pictures) }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton({ pick(owner.id) }, enabled = !busy) { Text("选择背景图片") }
                if (owner.wallpaper != null && owner.animated == true)
                    TextButton({ change { it.copy(animated = false) } }) { Text("恢复图片") }
                TextButton({ change { it.copy(animated = true) } }) { Text("动态渐变") }
                TextButton({ change { it.copy(wallpaper = null, animated = false) } }) { Text("清除背景") }
            }
            Percentage("背景不透明度", owner.opacity ?: 30) { v -> change { it.copy(opacity = v) } }
        }
    }
    Panel {
        SectionTitle("回复身份")
        Choices(listOf(null to "助手与模型", "assistant" to "仅助手", "model" to "仅模型"), o.identity) { v ->
            app.edit { it.copy(identity = v) }
        }
        Toggle("模型图标", o.modelIcon != false) { v -> app.edit { it.copy(modelIcon = v) } }
        Toggle("显示上下文占用", o.showWindow != false) { v -> app.edit { it.copy(showWindow = v) } }
        Toggle("显示消息数", o.showCount != false) { v -> app.edit { it.copy(showCount = v) } }
    }
    Panel {
        SectionTitle("消息样式")
        Toggle("显示气泡", o.bubbles != false) { v -> app.edit { it.copy(bubbles = v) } }
        if (o.bubbles != false) {
            Percentage("气泡不透明度", o.bubbleOpacity ?: 100) { v -> app.edit { it.copy(bubbleOpacity = v) } }
            Toggle("按空行拆分气泡", o.splitParagraphs == true) { v -> app.edit { it.copy(splitParagraphs = v) } }
        }
        Toggle("突出引号内文字", o.highlightQuotes == true) { v -> app.edit { it.copy(highlightQuotes = v) } }
        Toggle("思考与工具使用卡片", o.stepCards == true) { v -> app.edit { it.copy(stepCards = v) } }
        Toggle("完成后收起思考", o.foldThought != false) { v -> app.edit { it.copy(foldThought = v) } }
        Toggle("玻璃输入框", o.glassInput != false) { v -> app.edit { it.copy(glassInput = v) } }
    }
    Panel {
        SectionTitle("消息导航")
        Choices(listOf(null to "默认", "left" to "左侧", "right" to "右侧", "off" to "隐藏"), o.navigation) { v ->
            app.edit { it.copy(navigation = v) }
        }
        Text("左右导航支持逐条定位提问。", style = MaterialTheme.typography.bodySmall)
        Toggle("向左滑动打开对话地图", o.swipeMap == true) { v -> app.edit { it.copy(swipeMap = v) } }
    }
}
