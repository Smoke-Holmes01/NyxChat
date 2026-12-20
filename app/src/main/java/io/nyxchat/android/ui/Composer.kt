package io.nyxchat.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke as DrawStroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun Composer(
    vm: Workspace,
    maxLines: Int,
    chat: Chat,
    ownerName: String,
    o: Options,
    work: Active?,
    messageCount: Int,
    drawingImages: List<NumberedImage>?,
    drawingBoundary: Long,
    usedTokens: Long?,
    contextWindow: Int,
    target: Target?,
    onOpenModelPicker: () -> Unit,
    onOpenThinking: () -> Unit,
    onQueue: () -> Unit,
    onOcr: (String) -> Unit,
    onOpenSummary: () -> Unit,
) {
    val app = vm.app
    val scheme = MaterialTheme.colorScheme
    val tokens = LocalNyxTokens.current
    var pasted by remember(chat.id, chat.revision) { mutableStateOf(chat.pasted) }
    var field by remember(chat.id, chat.revision) {
        mutableStateOf(TextFieldValue(chat.draft, TextRange(chat.draft.length)))
    }
    val text = field.text
    var editing by remember { mutableStateOf<String?>(null) }
    val picker = (LocalActivity.current as MainActivity).draftPicker
    val loading = vm.imports.busy(chat.id)
    val review = vm.imports.review?.takeIf { it.id == chat.id }
    val publishing = (loading && vm.imports.publishing) || review != null
    var showWeb by remember { mutableStateOf(false) }
    if (showWeb) WebModeSheet(vm, chat, o) { showWeb = false }
    var showPlusSheet by remember { mutableStateOf(false) }
    val pictures = chat.pictures.images()
    val imageCount = drawingImages?.size
    var chooseImages by remember(chat.id, chat.revision) { mutableStateOf(false) }
    val candidates = remember(drawingImages, drawingBoundary, chat.pictures) {
        if (drawingImages == null) emptyList() else (drawingImages.filter { it.seq > drawingBoundary } +
            pictures.mapIndexed { i, name -> NumberedImage(drawingImages.size + i + 1, name, "", Long.MAX_VALUE, false) }
        ).takeLast(80)
    }

    var expanded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(review) {
        if (review == null) return@LaunchedEffect
        if (review.revision == chat.revision) {
            field = TextFieldValue(review.draft, TextRange(review.draft.length))
            expanded = true
        }
        vm.imports.reviewed()
    }
    fun change(value: String) {
        field = TextFieldValue(value, TextRange(value.length))
        vm.engine.saveDraft(chat, text = value)
    }
    fun insert(next: TextFieldValue) {
        val value = next.text
        if (value == text) { field = next; return }
        val selection = field.selection.min until field.selection.max
        val split = try { splitPaste(text, value, o.pasteLimit ?: DEFAULT_PASTE_LIMIT, pasted, selection) }
            catch (e: Problem) { app.report(e.detail); return }
        if (split == null) {
            if (value.length <= TEXT_LIMIT) { field = next; vm.engine.saveDraft(chat, text = value) }
            else app.report("草稿最多 15 万字符")
        } else {
            field = TextFieldValue(split.text, TextRange(selection.first.coerceAtMost(split.text.length)))
            pasted = split.attachment
            vm.engine.saveDraft(chat, text = split.text, pasted = split.attachment)
        }
    }
    @Composable fun DraftAttachments() {
        Attachments(pasted, chat.media, app.pictures, saveText = { value ->
            pasted = value.ifEmpty { null }
            vm.engine.saveDraft(chat, pasted = value)
        }, remove = { vm.engine.removeMedia(chat, it) })
    }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    fun sendDraft() {
        if (work == null && !loading && !publishing && (text.isNotBlank() || pictures.isNotEmpty() || pasted != null || chat.media != null)) {
            focusManager.clearFocus()
            vm.focus = null
            vm.engine.send(chat, o, text)
        }
    }
    if (expanded) Dialog({ expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(12.dp)) {
                TopBackBar("编辑草稿 · ${text.length} 字符", onBack = { expanded = false })
                DraftAttachments()
                OutlinedTextField(field, ::insert, modifier = Modifier.fillMaxWidth().weight(1f), readOnly = publishing)
                Button({ expanded = false }, Modifier.fillMaxWidth()) { Text("完成") }
            }
        }
    }
    fun update(files: List<String>) {
        val changed = pictures.indices.firstOrNull { pictures[it] != files.getOrNull(it) }
        val next = if (imageCount != null && changed != null) text.changedImages(imageCount + changed + 1) else text
        if (next != text) {
            field = TextFieldValue(next, TextRange(next.length))
            app.report("参考图已变化，请重新核对")
        }
        vm.engine.saveDraft(chat, text = next, files = files.joinToString(","))
    }
    fun choose(source: DraftSource) {
        showPlusSheet = false
        picker.open(source, chat, messageCount)
    }

    val glass = o.glassInput != false
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        if (glass) Frost(RoundedCornerShape(26.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = if (glass) glassTint() else scheme.surface,
            shape = RoundedCornerShape(26.dp),
            border = if (glass) BorderStroke(1.2.dp, glassBorderBrush(tokens))
            else BorderStroke(1.dp, tokens.cardBorderStrong),
            shadowElevation = if (glass) 0.dp else 2.dp,
            tonalElevation = if (glass) 0.dp else 2.dp,
        ) {
            Column(Modifier.padding(bottom = 8.dp)) {
                DraftAttachments()
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (chat.webMode != null) {
                    val config = remember(o.web) { o.webConfig() }
                    val suffix = when (chat.webMode) {
                        WebMode.SEARCH -> " · " + config.search.service.title
                        WebMode.READ -> " · " + config.reader.service.title
                        else -> ""
                    }
                    AssistChip({ showWeb = true }, { Text(chat.webMode.title + suffix) },
                        modifier = Modifier.padding(start = 14.dp),
                        leadingIcon = { Icon(NyxIcons.Globe, null, Modifier.size(16.dp)) })
                }

                if (pictures.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(start = 12.dp, end = 12.dp, top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        pictures.forEachIndexed { index, file ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(84.dp)) {
                                    AsyncImage(
                                        model = app.pictures.file(file),
                                        contentDescription = "编辑图片",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(RoundedCornerShape(12.dp))
                                            .border(1.dp, tokens.cardBorder, RoundedCornerShape(12.dp))
                                            .clickable { editing = file },
                                    )
                                    if (imageCount != null) Surface(
                                        shape = RoundedCornerShape(6.dp), color = Color(0xCC131218),
                                        modifier = Modifier.align(Alignment.TopStart)
                                    ) {
                                        Text("图 ${imageCount + index + 1}", color = Color.White, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(4.dp))
                                    }
                                }
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    IconButton(onClick = { update(pictures - file) }) {
                                        Icon(NyxIcons.Close, contentDescription = "移除图片",
                                            tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                    }
                                    TextButton(onClick = { onOcr(file) }, contentPadding = PaddingValues(4.dp)) {
                                        Text("识字", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                    Text(
                        if (imageCount != null) "点缩略图编辑，改图请按图号说明各自用途" else "点缩略图裁剪或标注",
                        color = scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(start = 14.dp, top = 6.dp),
                    )
                }

                // A rewind can restore focus before the previous empty layout has been
                // measured again. Keep the layout and cursor on the same draft revision.
                key(chat.revision) {
                    TextField(
                        value = field,
                        onValueChange = ::insert,
                        readOnly = publishing,
                        keyboardOptions = KeyboardOptions(imeAction = if (o.enterSend == true) ImeAction.Send else ImeAction.Default),
                        keyboardActions = KeyboardActions(onSend = { sendDraft() }),
                        trailingIcon = {
                            IconButton({ expanded = true }) { Icon(NyxIcons.Edit, "全屏编辑", Modifier.size(18.dp)) }
                        },
                        placeholder = { Text("和 $ownerName 聊点什么…", color = scheme.onSurfaceVariant) },
                        maxLines = maxLines,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp).onPreviewKeyEvent { event ->
                            val enter = event.key == Key.Enter || event.key == Key.NumPadEnter
                            if (o.enterSend == true && enter && !event.isShiftPressed) {
                                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) sendDraft()
                                true
                            } else false
                        },
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Reserve the send, add and queue controls before measuring the model label.
                    Row(Modifier.weight(1f).padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            onClick = onOpenModelPicker,
                            shape = RoundedCornerShape(17.dp),
                            color = tokens.glassSurface,
                            border = BorderStroke(1.dp, tokens.cardBorder),
                            modifier = Modifier.weight(1f, fill = false).height(34.dp)
                                .semantics { contentDescription = "切换模型" },
                        ) {
                            if (target == null) Box(Modifier.width(40.dp), contentAlignment = Alignment.Center) {
                                Icon(NyxIcons.ModelNodes, null, tint = scheme.onSurface, modifier = Modifier.size(18.dp))
                            } else Row(
                                Modifier.padding(start = 8.dp, end = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                ModelBadge(target.model.remote, target.model.alias, target.provider, 20.dp)
                                Text(target.model.label(), maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelLarge, color = scheme.onSurface)
                            }
                        }
                        Surface(
                            onClick = onOpenThinking,
                            shape = RoundedCornerShape(17.dp),
                            color = tokens.glassTint,
                            border = BorderStroke(1.dp, tokens.lavender.copy(alpha = 0.7f)),
                            modifier = Modifier.size(width = 40.dp, height = 34.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(NyxIcons.ThinkingSpark, contentDescription = "思考强度", tint = scheme.primary, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    if (chat.queue != null || work?.label == "生成回复") {
                        val size = remember(chat.queue) { chat.queued().size }
                        TextButton(onQueue, contentPadding = PaddingValues(4.dp)) { Text("追问 $size", maxLines = 1) }
                    } else if (work != null && !work.label.startsWith("生成回复") && work.label != "接收工具参数" &&
                        !work.label.startsWith("执行 · ") && !work.label.startsWith("等待批准 · ")) {
                        Box(Modifier.widthIn(max = 84.dp).padding(end = 4.dp)) {
                            CapabilityTag(work.label + "…", tokens.glassTint, scheme.primary, maxLines = 1)
                        }
                    }

                    // Bottom-right: '+' extension sheet + Send / Stop circle
                    Surface(
                        onClick = { showPlusSheet = true },
                        shape = CircleShape,
                        color = tokens.glassSurface,
                        border = BorderStroke(1.dp, tokens.cardBorder),
                        modifier = Modifier.size(36.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(NyxIcons.Plus, contentDescription = "扩展功能", tint = scheme.onSurface, modifier = Modifier.size(18.dp))
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    if (work == null) {
                        val canSend = !loading && !publishing && (text.isNotBlank() || pictures.isNotEmpty() || pasted != null || chat.media != null)
                        Surface(
                            onClick = ::sendDraft,
                            enabled = canSend,
                            shape = CircleShape,
                            color = if (canSend) tokens.lavender else scheme.surfaceContainerHigh,
                            border = BorderStroke(
                                1.dp,
                                if (canSend) tokens.glassHighlightTop else tokens.cardBorder,
                            ),
                            modifier = Modifier.size(38.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    NyxIcons.ArrowUp,
                                    contentDescription = "发送",
                                    tint = if (canSend) tokens.onLavender else tokens.mutedText,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    } else {
                        Surface(
                            onClick = { vm.engine.stop(chat.id, work.request) },
                            shape = CircleShape,
                            color = tokens.softErrorBg,
                            border = BorderStroke(1.dp, tokens.softErrorFg.copy(alpha = 0.5f)),
                            modifier = Modifier.size(38.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(NyxIcons.Close, contentDescription = "停止", tint = tokens.softErrorFg, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    if (chooseImages && work == null && drawingImages != null) {
        DrawingPicker(app, candidates, text, { chooseImages = false }) { draft ->
            change(draft)
            chooseImages = false
        }
    }
    if (showPlusSheet) {
        val areas by remember { vm.dao.areas() }.collectAsState(emptyList())
        val grants by remember { vm.dao.grants() }.collectAsState(emptyList())
        val folder by remember(chat.id) { vm.dao.observeDirectory(chat.id) }.collectAsState(null)
        val areaId = grants.find { it.owner == chat.assistant }?.area
        ComposerPlusSheet(
            area = areas.find { it.id == areaId },
            folder = folder?.path.orEmpty(),
            options = o,
            messageCount = messageCount,
            usedTokens = usedTokens,
            contextWindow = contextWindow,
            hasSummary = chat.summary.isNotEmpty(),
            onCamera = { choose(DraftSource.CAMERA) },
            onGallery = { choose(DraftSource.GALLERY) },
            onMedia = { choose(DraftSource.MEDIA) },
            onDocument = { choose(DraftSource.DOCUMENT) },
            mode = chat.webMode,
            onDrawing = if (work != null || drawingImages == null ||
                candidates.isEmpty() && text.drawingDraft().second.isEmpty()) null
                else ({ showPlusSheet = false; chooseImages = true }),
            onWeb = { showPlusSheet = false; showWeb = true },
            onTools = { showPlusSheet = false; vm.openTools(chat.assistant) },
            onTerminal = { showPlusSheet = false; vm.openTerminal() },
            onWork = { browse -> showPlusSheet = false; vm.openWork(browse) },
            onCompress = { showPlusSheet = false; onOpenSummary() },
            onDismiss = { showPlusSheet = false },
        )
    }

    editing?.let { name ->
        PhotoEditor(app, name, { editing = null }) { saved ->
            update(pictures.map { if (it == name) saved else it })
            editing = null
        }
    }
}

@Composable
private fun PlusActionTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    wip: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val tokens = LocalNyxTokens.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = tokens.glassTint,
        border = if (wip) BorderStroke(1.dp, tokens.wipBorder) else BorderStroke(1.dp, glassBorderBrush(tokens)),
        modifier = modifier.height(84.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(icon, contentDescription = label, tint = scheme.primary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.height(6.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = scheme.onSurface, maxLines = 1)
            if (wip) {
                Spacer(Modifier.height(4.dp))
                WipBadge()
            }
        }
    }
}

@Composable
private fun ComposerPlusSheet(
    options: Options,
    messageCount: Int,
    usedTokens: Long?,
    contextWindow: Int,
    hasSummary: Boolean,
    onCamera: () -> Unit,
    onGallery: () -> Unit,
    onDocument: () -> Unit,
    onMedia: () -> Unit,
    mode: WebMode?,
    onDrawing: (() -> Unit)?,
    onWeb: () -> Unit,
    onTools: () -> Unit,
    area: WorkArea?,
    folder: String,
    onTerminal: () -> Unit,
    onWork: (Boolean) -> Unit,
    onCompress: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val tokens = LocalNyxTokens.current
    val ratio = if (usedTokens != null && contextWindow > 0) {
        (usedTokens.toFloat() / contextWindow.toFloat()).coerceIn(0f, 1f)
    } else 0f

    NyxBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Top row of 4 frosted action tiles matching Stitch layout (NO Sketch)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PlusActionTile(NyxIcons.Camera, "拍照", onCamera, Modifier.weight(1f))
                PlusActionTile(NyxIcons.Gallery, "相册", onGallery, Modifier.weight(1f))
                PlusActionTile(NyxIcons.UploadFile, "音视频", onMedia, Modifier.weight(1f))
                PlusActionTile(NyxIcons.UploadFile, "导入文档", onDocument, Modifier.weight(1f))
            }

            Text(
                "文档在本机解析，提取的文字会先放入草稿。支持 TXT、DOCX、PPTX、EPUB 和部分系统上的文字 PDF。音视频合计最多 12 MiB。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            if (onDrawing != null) SettingRowCard(
                icon = NyxIcons.Gallery,
                iconTint = scheme.primary,
                iconBg = scheme.primaryContainer,
                title = "改图参考",
                subtitle = "选择图片、排列顺序并填写用途",
                onClick = onDrawing,
            )
            SettingRowCard(
                icon = NyxIcons.Globe,
                iconTint = scheme.primary,
                iconBg = scheme.primaryContainer,
                title = "联网搜索",
                subtitle = mode?.title ?: "已关闭 · 点击选择模式",
                onClick = onWeb,
                trailing = {
                    Switch(
                        checked = mode != null,
                        onCheckedChange = { onWeb() },
                        colors = nyxSwitchColors(),
                    )
                },
            )
            SettingRowCard(
                icon = NyxIcons.WorkspaceCube,
                iconTint = scheme.primary,
                iconBg = scheme.primaryContainer,
                title = "工作区",
                subtitle = if (area == null) "未绑定 · 管理授权或选择目录" else "${area.title} · /workspace/$folder",
                onClick = { onWork(area != null) },
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(onClick = { onWork(false) }, modifier = Modifier.size(34.dp)) {
                            Icon(NyxIcons.SettingsGear, contentDescription = "管理工作区", tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = { onWork(true) }, modifier = Modifier.size(34.dp)) {
                            Icon(NyxIcons.Folder, contentDescription = "选择工作目录", tint = scheme.onSurface, modifier = Modifier.size(18.dp))
                        }
                    }
                },
            )
            SettingRowCard(
                icon = NyxIcons.Terminal,
                iconTint = scheme.primary,
                iconBg = scheme.primaryContainer,
                title = "Linux 终端",
                subtitle = "PRoot 沙箱标签与后台任务",
                onClick = onTerminal,
                trailing = {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(tokens.glassTint),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(NyxIcons.Terminal, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(17.dp))
                    }
                },
            )
            SettingRowCard(
                icon = NyxIcons.ExtensionPuzzle,
                iconTint = scheme.primary,
                iconBg = scheme.primaryContainer,
                title = "扩展工具",
                subtitle = "本机工具 · MCP · Agent Skills",
                onClick = onTools,
            )

            // Highlighted implemented card: Compress History / Summary
            Surface(
                onClick = onCompress,
                shape = RoundedCornerShape(22.dp),
                color = tokens.glassSurfaceStrong,
                border = BorderStroke(1.3.dp, glassBorderBrush(tokens, emphasized = true)),
                shadowElevation = if (tokens.isDark) 0.dp else 2.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(scheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(NyxIcons.Compress, null, tint = scheme.primary, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (hasSummary) "对话摘要（已压缩）" else "压缩历史 / 对话摘要",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "手动压缩、查看或编辑摘要",
                            color = scheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.End) {
                        if (options.showCount != false) Text("$messageCount 条消息", style = MaterialTheme.typography.labelMedium)
                        val usageLabel = if (usedTokens != null && contextWindow > 0) {
                            "${formatContextWindow(usedTokens)} / ${formatContextWindow(contextWindow.toLong())}"
                        } else if (contextWindow > 0) {
                            "窗口 ${formatContextWindow(contextWindow.toLong())}"
                        } else "上下文未知"
                        if (options.showWindow != false) Text(usageLabel, color = scheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                    }
                    Spacer(Modifier.width(10.dp))
                    if (options.showWindow != false) CircularProgressIndicator(
                        progress = { ratio },
                        strokeWidth = 2.8.dp,
                        color = tokens.lavender,
                        trackColor = tokens.cardBorder,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

private data class Stroke(val from: Offset, val to: Offset)

@Composable
private fun PhotoEditor(app: NyxApp, name: String, close: () -> Unit, save: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val bitmap by produceState<Bitmap?>(null, name) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(app.pictures.file(name).path) }
        if (value == null) {
            app.report("图片无法打开")
            close()
        }
    }
    val source = bitmap ?: return
    var cropMode by remember { mutableStateOf(true) }
    var crop by remember { mutableStateOf<Stroke?>(null) }
    val marks = remember { mutableStateListOf<Stroke>() }
    var busy by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme

    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            color = Color(0xFF0D0C12),
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Top Bar: < | Segmented (裁剪 / 标注) | 重置
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        onClick = close,
                        shape = CircleShape,
                        color = Color(0xFF23202E),
                        modifier = Modifier.size(38.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(NyxIcons.Back, contentDescription = "关闭", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Color(0xFF1E1C28),
                        border = BorderStroke(1.dp, Color(0xFF3A354D)),
                    ) {
                        Row(Modifier.padding(3.dp)) {
                            listOf(true to "裁剪", false to "标注").forEach { (isCrop, label) ->
                                val active = cropMode == isCrop
                                Surface(
                                    onClick = { cropMode = isCrop },
                                    shape = RoundedCornerShape(50),
                                    color = if (active) Color(0xFF382A59) else Color.Transparent,
                                ) {
                                    Text(
                                        label,
                                        color = if (active) Color(0xFFC8B3FF) else Color(0xFF9A94AD),
                                        style = MaterialTheme.typography.labelLarge,
                                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 7.dp),
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { marks.clear(); crop = null }) {
                        Text("重置", color = Color(0xFF9A94AD))
                    }
                }

                Spacer(Modifier.height(6.dp))
                Text(
                    if (cropMode) "拖动框选要保留的区域，切换「标注」可手绘红线" else "在图片上拖动绘制红色标注线",
                    color = Color(0xFF9A94AD),
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(14.dp))

                // Image Canvas
                val ratio = source.width.toFloat() / source.height
                val image = remember(source) { source.asImageBitmap() }
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(
                        modifier = Modifier
                            .aspectRatio(ratio)
                            .semantics { contentDescription = "图像编辑区" }
                            .pointerInput(cropMode) {
                                fun unit(point: Offset) = Offset(
                                    (point.x / size.width).coerceIn(0f, 1f),
                                    (point.y / size.height).coerceIn(0f, 1f),
                                )
                                detectDragGestures(onDragStart = { if (cropMode) crop = Stroke(unit(it), unit(it)) }) { change, _ ->
                                    if (cropMode) crop = crop?.copy(to = unit(change.position))
                                    else marks.add(Stroke(unit(change.previousPosition), unit(change.position)))
                                    change.consume()
                                }
                            },
                    ) {
                        fun point(p: Offset) = Offset(p.x * size.width, p.y * size.height)
                        drawImage(image, dstSize = androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt()))
                        marks.forEach {
                            drawLine(Color(0xFFE86B6B), point(it.from), point(it.to), size.width * 0.009f)
                        }
                        crop?.let {
                            val box = Rect(point(it.from), point(it.to))
                            val left = minOf(box.left, box.right)
                            val top = minOf(box.top, box.bottom)
                            val w = abs(box.width)
                            val h = abs(box.height)
                            val scrim = Color(0x9908070C)
                            drawRect(scrim, Offset.Zero, Size(size.width, top))
                            drawRect(scrim, Offset(0f, top + h), Size(size.width, (size.height - (top + h)).coerceAtLeast(0f)))
                            drawRect(scrim, Offset(0f, top), Size(left, h))
                            drawRect(scrim, Offset(left + w, top), Size((size.width - (left + w)).coerceAtLeast(0f), h))
                            drawRect(
                                color = Color(0xFFF6D56B),
                                topLeft = Offset(left, top),
                                size = Size(w, h),
                                style = DrawStroke(width = 4f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f)),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    "裁剪与红色标注将在发送前本地渲染合成",
                    color = Color(0xFF6D6780),
                    style = MaterialTheme.typography.labelSmall,
                )
                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = close,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, Color(0xFF423D54)),
                        modifier = Modifier.weight(1f).height(46.dp),
                    ) {
                        Text("取消", color = Color(0xFFEAE6F5))
                    }
                    Button(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            val lines = marks.toList()
                            val box = crop
                            scope.launch {
                                try {
                                    val file = withContext(Dispatchers.Default) {
                                        val copy = source.copy(Bitmap.Config.ARGB_8888, true)
                                        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                            color = android.graphics.Color.RED
                                            strokeWidth = source.width * 0.009f
                                            strokeCap = Paint.Cap.ROUND
                                        }
                                        val canvas = android.graphics.Canvas(copy)
                                        lines.forEach {
                                            canvas.drawLine(
                                                it.from.x * copy.width, it.from.y * copy.height,
                                                it.to.x * copy.width, it.to.y * copy.height, pen,
                                            )
                                        }
                                        val result = if (box == null) copy else {
                                            val left = (minOf(box.from.x, box.to.x) * copy.width).roundToInt()
                                            val top = (minOf(box.from.y, box.to.y) * copy.height).roundToInt()
                                            val right = (maxOf(box.from.x, box.to.x) * copy.width).roundToInt()
                                            val bottom = (maxOf(box.from.y, box.to.y) * copy.height).roundToInt()
                                            if (right <= left || bottom <= top) throw Problem("请重新框选裁剪区域")
                                            Bitmap.createBitmap(copy, left, top, right - left, bottom - top)
                                        }
                                        app.pictures.save(result)
                                    }
                                    save(file)
                                } catch (e: Exception) {
                                    app.report(e.explain())
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(containerColor = scheme.primaryContainer, contentColor = scheme.primary),
                        modifier = Modifier.weight(1f).height(46.dp),
                    ) {
                        Text("应用")
                    }
                }
            }
        }
    }
}
