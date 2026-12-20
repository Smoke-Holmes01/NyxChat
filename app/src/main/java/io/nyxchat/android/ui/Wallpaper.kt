package io.nyxchat.android

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import kotlin.math.max

private class WallpaperLayer(val layer: GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
}

private val LocalWallpaper = compositionLocalOf<WallpaperLayer?> { null }

@Composable
internal fun WallpaperScene(owner: Assistant, pictures: Pictures, content: @Composable () -> Unit) {
    val bitmap = owner.wallpaper != null && owner.animated != true
    val layer = rememberGraphicsLayer()
    val wallpaper = remember(layer) { WallpaperLayer(layer) }
    Box(Modifier.fillMaxSize().clipToBounds()) {
        if (bitmap) {
            Box(Modifier.matchParentSize().onGloballyPositioned { wallpaper.origin = it.positionInRoot() }
                .drawWithContent {
                    layer.record { this@drawWithContent.drawContent() }
                    drawLayer(layer)
                }) { ChatBackdrop(owner, pictures) }
        } else ChatBackdrop(owner, pictures)
        CompositionLocalProvider(LocalWallpaper provides if (bitmap) wallpaper else null) { content() }
    }
}

// Reuse the decoded wallpaper at its actual screen offset. Blur only the glass,
// never the controls or text. Older Android versions use the translucent tint.
@Composable
internal fun BoxScope.Frost(shape: Shape = RectangleShape) {
    val wallpaper = LocalWallpaper.current ?: return
    if (android.os.Build.VERSION.SDK_INT < 31) return
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.matchParentSize().clip(shape)
        .onGloballyPositioned { offset = it.positionInRoot() }
        .blur(12.dp).drawBehind {
            val delta = wallpaper.origin - offset
            translate(delta.x, delta.y) { drawLayer(wallpaper.layer) }
        })
}

@Composable
internal fun glassTint() = MaterialTheme.colorScheme.surface.copy(alpha = if (LocalNyxTokens.current.isDark) .49f else .39f)

@Composable
internal fun WallpaperImage(owner: Assistant, pictures: Pictures, opacity: Float) {
    val fit = owner.wallpaperFit == true
    val x = if (fit) 0f else (owner.wallpaperX ?: 0f).coerceIn(-1f, 1f)
    val y = if (fit) 0f else (owner.wallpaperY ?: 0f).coerceIn(-1f, 1f)
    val scale = if (fit) 1f else (owner.wallpaperZoom ?: 1f).coerceIn(1f, 5f)
    val file = pictures.file(owner.wallpaper ?: return)
    if (fit) AsyncImage(file, null, Modifier.fillMaxSize().blur(24.dp), contentScale = ContentScale.Crop, alpha = opacity * .48f)
    AsyncImage(file, null, Modifier.fillMaxSize().graphicsLayer {
        scaleX = scale
        scaleY = scale
        transformOrigin = TransformOrigin((x + 1f) / 2, (y + 1f) / 2)
    }, alignment = androidx.compose.ui.BiasAlignment(x,y),
        contentScale = if (fit) ContentScale.Fit else ContentScale.Crop, alpha = opacity)
}

@Composable
internal fun WallpaperPreview(owner: Assistant, pictures: Pictures, close: () -> Unit, save: (Assistant) -> Unit) {
    var draft by remember(owner.id, owner.wallpaper) { mutableStateOf(owner) }
    var controls by remember { mutableStateOf(true) }
    val file = pictures.file(owner.wallpaper ?: return)
    val aspect by produceState(1f, file) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val info = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(file.path, info)
            info.outWidth.coerceAtLeast(1).toFloat() / info.outHeight.coerceAtLeast(1)
        }
    }
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding()) {
            WallpaperScene(draft, pictures) {
                Box(Modifier.fillMaxSize().pointerInput(aspect) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        if (draft.wallpaperFit == true && zoom <= 1f) return@detectTransformGestures
                        val z = ((draft.wallpaperZoom ?: 1f) * zoom).coerceIn(1f, 5f)
                        val dx = max(size.width.toFloat(), size.height * aspect) * z - size.width
                        val dy = max(size.height.toFloat(), size.width / aspect) * z - size.height
                        fun shift(bias: Float?, drag: Float, overflow: Float) =
                            if (overflow < 1f) 0f else ((bias ?: 0f) - 2f * drag / overflow).coerceIn(-1f, 1f)
                        draft = draft.copy(wallpaperFit = false, wallpaperZoom = z,
                            wallpaperX = shift(draft.wallpaperX, pan.x, dx), wallpaperY = shift(draft.wallpaperY, pan.y, dy))
                    }
                }.clickable { controls = !controls })
                Column(Modifier.fillMaxSize()) {
                    Box {
                        Frost()
                        Row(Modifier.fillMaxWidth().background(glassTint()).padding(horizontal = 12.dp).height(60.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (controls) TextButton(close) { Text("取消") } else Icon(NyxIcons.Menu, null)
                            Text(if (controls) "壁纸预览" else "  新对话 · ${owner.name}", Modifier.weight(1f), maxLines = 1)
                            if (controls) TextButton({ save(draft); close() }) { Text("保存") }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    if (controls) Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = .90f),
                        modifier = Modifier.padding(12.dp)) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val fit = draft.wallpaperFit == true
                                FilterChip(!fit, { draft = draft.copy(wallpaperFit = false) }, { Text("铺满") })
                                Spacer(Modifier.width(8.dp))
                                FilterChip(fit, { draft = draft.copy(wallpaperFit = true) }, { Text("完整显示") })
                                Spacer(Modifier.weight(1f))
                                TextButton({ draft = draft.copy(wallpaperFit = false, wallpaperZoom = null, wallpaperX = null, wallpaperY = null) }) { Text("重置") }
                            }
                            Text("不透明度 ${draft.opacity ?: 30}% · 轻点壁纸预览", style = MaterialTheme.typography.bodySmall)
                            NyxSlider((draft.opacity ?: 30).toFloat(), { draft = draft.copy(opacity = it.toInt()) }, 0f..100f, 19)
                        }
                    }
                    Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).clip(RoundedCornerShape(26.dp))) {
                        Frost()
                        Column(Modifier.fillMaxWidth().background(glassTint()).padding(16.dp)) {
                            Text("和 ${owner.name} 聊点什么…")
                            Spacer(Modifier.height(20.dp))
                            Row { Icon(NyxIcons.ThinkingSpark, null); Spacer(Modifier.weight(1f)); Icon(NyxIcons.Plus, null); Icon(NyxIcons.ArrowUp, null) }
                        }
                    }
                }
            }
        }
    }
}
