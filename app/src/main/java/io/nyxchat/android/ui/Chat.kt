package io.nyxchat.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.getSelectedText
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import java.io.File

// A single message can be taller than many screens. Measure it before aligning
// its action row with the bottom, including the list's trailing padding.
private suspend fun LazyListState.scrollToMessageEnd(index: Int, animate: Boolean = false) {
    if (layoutInfo.visibleItemsInfo.none { it.index == index }) scrollToItem(index)
    val layout = layoutInfo
    val item = layout.visibleItemsInfo.lastOrNull { it.index == index } ?: return
    val distance = item.offset + item.size + layout.afterContentPadding - layout.viewportEndOffset
    if (distance <= 0) return
    if (animate) animateScrollBy(distance.toFloat()) else scrollBy(distance.toFloat())
}

@Composable
fun ChatScreen(vm: Workspace, onOpenDrawer: () -> Unit) {
    val initial = vm.initial
    val chatValue by remember(initial.id) { vm.dao.observe(initial.id).map { it ?: initial } }.collectAsState(null)
    val chat = chatValue ?: return
    // Use the same list for this frame's rows and scroll targets. Room can publish an
    // empty list while the previous viewport observer is still handling an IME resize.
    val frame = remember(chat.id) { vm.app.db.watchFrame(chat.id) }.collectAsState(null).value ?: return
    val items = frame.items
    val numbered = remember(items) { items.numberImages() }
    val imageNumbers = remember(numbered) { numbered.groupBy { it.message } }
    val owners by vm.assistants.collectAsState()
    val o by vm.options.collectAsState()
    val models by vm.models.collectAsState()
    val providers by vm.providers.collectAsState()
    val owner = owners.find { it.id == chat.assistant } ?: return
    val active by vm.engine.active.collectAsState()
    val work = active[chat.id]

    var rewind by remember { mutableStateOf<Message?>(null) }
    var deleteMsg by remember { mutableStateOf<Message?>(null) }
    var deleteChatConfirm by remember { mutableStateOf(false) }
    var summary by remember { mutableStateOf(false) }
    var showModelPicker by remember { mutableStateOf(false) }
    var showThinking by remember { mutableStateOf(false) }
    var recognize by remember { mutableStateOf<String?>(null) }
    var recognized by remember { mutableStateOf<String?>(null) }
    var tool by remember { mutableStateOf("") }
    var metrics by remember { mutableStateOf<Message?>(null) }
    var showMoreMenu by remember { mutableStateOf(false) }

    val latest = items.lastOrNull { it.role == USER }
    val state = rememberLazyListState()
    var slice by remember(chat.id, frame.version?.epoch) { mutableStateOf<HistorySlice?>(null) }
    val color = MaterialTheme.colorScheme
    val tokens = LocalNyxTokens.current
    val focus = vm.focus
    var follow by remember { mutableStateOf(true) }
    var bottomRequest by remember(items.lastOrNull()?.id) { mutableStateOf<Int?>(null) }

    val activeModelId = selected(chat, owner, o.global)
    val activeModel = models.find { it.id == activeModelId }
    val activeProvider = activeModel?.let { m -> providers.find { it.id == m.provider } }
    val drawingBoundary = if (!o.inherit && chat.provider != null && chat.provider != activeProvider?.id)
        items.lastOrNull()?.seq ?: chat.boundary else chat.boundary

    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress to state.canScrollForward }.collect { (moving, ahead) ->
            if (moving) follow = !ahead
        }
    }
    LaunchedEffect(items.size, focus, vm.focusRequest) {
        if (items.isEmpty()) return@LaunchedEffect
        val index = items.indexOfFirst { it.id == focus }
        if (index >= 0) {
            if (vm.focusEnd) {
                state.scrollToMessageEnd(index)
                follow = index == items.lastIndex
            } else {
                state.scrollToItem(index)
                follow = false
            }
        } else if (focus == null && bottomRequest == vm.focusRequest) {
            state.scrollToMessageEnd(items.lastIndex, animate = true)
            follow = true
        } else if (focus == null) {
            follow = o.followAnswer != false || work == null
            if (!follow && latest != null) state.scrollToItem(items.indexOf(latest))
            else state.scrollToMessageEnd(items.lastIndex)
        }
    }
    // The IME can resize the viewport after a sheet or drawer has closed.
    // Keep the tail aligned only while the reader hasn't scrolled away.
    LaunchedEffect(state, focus, vm.focusRequest, items.size, items.lastOrNull()?.id) {
        if (items.isEmpty() || (focus != null && (!vm.focusEnd || focus != items.last().id))) return@LaunchedEffect
        snapshotFlow { state.layoutInfo.viewportEndOffset }.drop(1).collect {
            if (follow && !state.isScrollInProgress) state.scrollToMessageEnd(items.lastIndex)
        }
    }
    LaunchedEffect(frame.recent.lastOrNull(), work?.label) {
        if (o.followAnswer != false && focus == null && follow && items.lastOrNull()?.role == BOT &&
            !state.isScrollInProgress) {
            withFrameNanos { }
            if (follow && !state.isScrollInProgress) state.scrollToMessageEnd(items.lastIndex)
        }
    }
    // Keep stable keys for every position. Only the older visible range plus a
    // margin needs full messages, even after jumping across thousands of rows.
    LaunchedEffect(state, frame.version?.epoch) {
        if (frame.earlier.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            val visible = state.layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) IntRange.EMPTY else visible.first().index..visible.last().index
        }.conflate().collect { visible ->
            if (visible.isEmpty()) return@collect
            val needed = (visible.first - 4).coerceAtLeast(0)..minOf(visible.last + 4, frame.earlier.lastIndex)
            if (needed.isEmpty()) slice = null
            else if (slice?.covers(needed) != true) {
                vm.app.db.loadEarlier(frame, visible)?.let { slice = it }
            }
        }
    }

    val font = readingFont(vm.app, o.fontFace)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Preserve room for the header, composer actions and the last message
        // when the IME leaves only a short viewport. The editor scrolls internally.
        val lineHeight = with(androidx.compose.ui.platform.LocalDensity.current) {
            MaterialTheme.typography.bodyLarge.lineHeight.toDp()
        }
        val composerLines = ((maxHeight - 270.dp) / lineHeight).toInt().coerceIn(1, 5)
        WallpaperScene(owner, vm.app.pictures) {
        Column(Modifier.fillMaxSize()) {
            // Minimalist single-row frosted glass top bar
            Box {
                Frost()
                Surface(color = glassTint()) {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onOpenDrawer) {
                            Icon(NyxIcons.Menu, contentDescription = "打开菜单", tint = color.onSurface)
                        }
                        Text(
                            chat.customTitle ?: chat.title.ifBlank { "新对话" },
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        IconButton(onClick = { vm.newChat(owner.id) }) {
                            Icon(NyxIcons.NewChat, contentDescription = "新对话", tint = color.onSurface)
                        }
                        Box {
                            IconButton(onClick = { showMoreMenu = true }) {
                                Icon(NyxIcons.MoreVert, contentDescription = "更多选项", tint = color.onSurface)
                            }
                            DropdownMenu(
                                expanded = showMoreMenu,
                                onDismissRequest = { showMoreMenu = false },
                                containerColor = tokens.glassSheetBg,
                                shape = RoundedCornerShape(18.dp),
                            ) {
                                if (items.isNotEmpty()) {
                                    DropdownMenuItem({ Text("对话地图") }, { showMoreMenu = false; tool = "map" })
                                    DropdownMenuItem({ Text("重新生成标题") }, { showMoreMenu = false; tool = "generate" }, enabled = work == null)
                                    DropdownMenuItem({ Text("导出对话") }, { showMoreMenu = false; tool = "export" }, enabled = work == null)
                                }
                                DropdownMenuItem({ Text("追问队列") }, { showMoreMenu = false; tool = "queue" })
                                DropdownMenuItem({ Text("会话提示词") }, { showMoreMenu = false; tool = "prompt" })
                                if (items.isNotEmpty() || chat.draft.isNotEmpty() || chat.hasAttachments() || chat.customTitle != null) {
                                    DropdownMenuItem({ Text("重命名") }, { showMoreMenu = false; tool = "title" })
                                    DropdownMenuItem({ Text(if (chat.pinned == true) "取消置顶" else "置顶对话") }, {
                                        showMoreMenu = false
                                        vm.engine.configure(chat) { it.copy(pinned = it.pinned != true) }
                                    })
                                }
                                HorizontalDivider(color = tokens.cardBorder)
                                DropdownMenuItem(
                                    text = { Text("删除对话", color = color.error) },
                                    leadingIcon = { Icon(NyxIcons.Delete, null, tint = color.error, modifier = Modifier.size(18.dp)) },
                                    onClick = {
                                        showMoreMenu = false
                                        deleteChatConfirm = true
                                    },
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = tokens.cardBorder.copy(alpha = 0.55f))
                }
            }

            }

            // Main chat body
            Box(Modifier.weight(1f).fillMaxWidth().mapSwipe(o.swipeMap == true && items.isNotEmpty()) { tool = "map" }) {
                if (items.isEmpty()) {
                    // Screen 01: Clean empty state (no setup card; error pops on send if unconfigured)
                    Column(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AssistantAvatarBadge(assistant = owner, size = 72.dp)
                        Spacer(Modifier.height(18.dp))
                        Text(
                            "和 ${owner.name} 聊点什么？",
                            style = MaterialTheme.typography.headlineSmall,
                            color = color.onSurface,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "对话记录保存在本机 · 直接连接所选服务商",
                            style = MaterialTheme.typography.bodySmall,
                            color = color.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        state = state,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                            val m = item as? Message ?: slice?.get(index)
                            if (m == null) {
                                Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
                                    Text("正在读取消息…", style = MaterialTheme.typography.bodySmall, color = color.onSurfaceVariant)
                                }
                                return@itemsIndexed
                            }
                            val last = m.id == items.last().id
                            val retry = if (last && latest != null && latest.imageReview != true && work == null &&
                                (m.role == USER || items.getOrNull(items.lastIndex - 1)?.role == USER)
                            ) {
                                { vm.focus = null; vm.engine.send(chat, o, "", m.id) }
                            } else null
                            Bubble(
                                m = m,
                                receiving = last && work?.label == "接收工具参数",
                                numbers = imageNumbers[m.id].orEmpty(),
                                options = o,
                                font = font,
                                usage = { metrics = m },
                                ocr = { recognize = it },
                                owner = owner,
                                pictures = vm.app.pictures,
                                latest = m.id == latest?.id,
                                found = m.id == focus,
                                onRewind = { rewind = m },
                                retry = retry,
                                onDelete = if (work == null) ({ deleteMsg = m }) else null,
                            )
                        }
                    }
                    ReadingNavigation(o.navigation, state, items, follow) { id ->
                        vm.locate(id)
                        bottomRequest = if (id == null) vm.focusRequest else null
                        follow = id == null
                    }
                }
            }

            PhoneBanner(vm, chat)
            val approvals by vm.engine.approvals.collectAsState()
            approvals[chat.id]?.let { ApprovalCard(vm, it) }
            if (activeProvider?.protocol == Protocol.CHATGPT && activeProvider.enabled) ManagePlan(vm, active = true)
            // Screen 02/03 Floating Composer Card
            Composer(
                vm = vm,
                maxLines = composerLines,
                chat = chat,
                ownerName = owner.name,
                o = o,
                work = work,
                messageCount = items.size,
                drawingImages = if (owner.drawing == true || chat.draft.needsImageReview()) numbered else null,
                drawingBoundary = drawingBoundary,
                usedTokens = items.lastOrNull { it.tokens != null }?.tokens,
                contextWindow = activeModel?.window ?: 0,
                target = if (activeModel != null && activeProvider != null) Target(activeModel, activeProvider) else null,
                onOpenModelPicker = { showModelPicker = true },
                onOpenThinking = { showThinking = true },
                onQueue = { tool = "queue" },
                onOcr = { recognize = it },
                onOpenSummary = { summary = true },
            )
        }
    }

    }
    if (showModelPicker) {
        RefreshNyxModels(vm)
        val inputs = remember(chat, owner, items, o.inherit) { ChatInputs(chat, owner, items, o.inherit) }
        val default = models.find { it.id == (owner.model ?: o.global) }
        val provider = providers.find { it.id == default?.provider }
        ModelPickerSheet(
            providers = providers,
            models = remember(models) { models.filter { it.chatCandidate() } },
            selectedId = chat.model ?: activeModelId,
            allowClear = chat.model != null,
            clearLabel = "恢复默认模型",
            clearIssue = if (default != null && provider != null) inputs.problem(Target(default, provider)) else "默认模型不可用",
            modelIssue = { model, service -> inputs.problem(Target(model, service)) },
            onSelect = { vm.engine.switch(chat, it, o) },
            onDismiss = { showModelPicker = false },
        )
    }
    if (tool == "queue") {
        val available = remember(numbered, drawingBoundary) { numbered.filter { it.seq > drawingBoundary }.takeLast(80) }
        QueueSheet(vm, chat, o, available) { tool = "" }
    }
    metrics?.let { MetricsSheet(vm, it) { metrics = null } }
    if (items.isNotEmpty() && (tool == "map" || tool == "export")) {
        val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
        ConversationTools(vm, chat, frame, tool == "export", { tool = "" }) { id, end ->
            tool = ""
            focusManager.clearFocus()
            vm.locate(id, end)
        }
    }
    fun utilityLabel(id: String?): String {
        val model = models.find { it.id == (id ?: activeModelId) } ?: return "未配置模型"
        return (providers.find { it.id == model.provider }?.name ?: "未知服务商") + " · " + model.label()
    }
    if (tool == "generate") Sheet("重新生成标题？", { tool = "" }, "生成", {
        tool = ""
        vm.engine.title(chat, o)
    }) {
        Text("将把上下文边界后的前四条文字节选发送给 ${utilityLabel(o.quickModel)}，可能计费。成功后替换当前标题。")
    }
    recognize?.let { file ->
        Sheet("识别图片文字？", { recognize = null }, "识别", {
            recognize = null
            vm.engine.ocr(chat, o, file) { recognized = it }
        }) { Text("只将这张图片和识别提示词发送给 ${utilityLabel(o.ocrModel)}，可能计费。") }
    }
    recognized?.let { result ->
        val context = LocalContext.current
        Sheet("识别结果", { recognized = null }, "复制", {
            copyText(context, result)
            recognized = null
        }) { SelectionContainer { Text(result) } }
    }
    if (tool == "title") {
        var value by remember { mutableStateOf(chat.customTitle ?: chat.title) }
        Sheet("重命名对话", { tool = "" }, accept = {
            val title = value.trim().ifEmpty { null }
            vm.engine.configure(chat) { it.copy(customTitle = title) }
            tool = ""
        }) { Field("标题，留空恢复自动标题", value) { value = it.take(100) } }
    }
    if (tool == "prompt") {
        var useOwner by remember { mutableStateOf(chat.prompt == null) }
        var value by remember { mutableStateOf(chat.prompt ?: owner.prompt) }
        Sheet("会话提示词", { tool = "" }, accept = {
            val prompt = if (useOwner) null else value
            vm.engine.configure(chat) { it.copy(prompt = prompt) }
            tool = ""
        }) {
            Toggle("跟随助手", useOwner) { useOwner = it }
            if (useOwner) Text(owner.prompt.ifEmpty { "助手未设置提示词" })
            else Field("仅本对话生效，留空不发送", value, true) { value = it }
        }
    }
    if (showThinking) {
        var level by remember(chat.id) { mutableStateOf(chat.effort) }
        NyxBottomSheet(onDismissRequest = { showThinking = false }) {
            Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
                Text("思考强度", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(12.dp))
                EffortSlider(level, true, finished = {
                    val choice = level
                    vm.engine.configure(chat) { it.copy(effort = choice) }
                }) { level = it }
            }
        }
    }
    if (summary) {
        SummarySheet(
            vm = vm,
            chat = chat,
            o = o,
            idle = work == null,
            messages = items,
            close = { summary = false },
        )
    }
    rewind?.let { q ->
        val count = items.count { it.seq >= q.seq }
        val isEdit = q.id == latest?.id
        Sheet(
            title = if (isEdit) "编辑最后一次提问" else "返回到发送前",
            close = { rewind = null },
            action = "确认",
            accept = {
                vm.focus = null
                vm.engine.rewind(chat.id, q.id)
                rewind = null
            },
        ) {
            Text("将移出 $count 条消息，把提问和图片放回输入框，等待手动发送。")
            if (q.imageReview == true) Text("图号已变化，请在草稿中重新核对改图参考。", color = color.error)
            if (chat.draft.isNotEmpty() || chat.hasAttachments()) {
                Text("当前未发送的草稿将被替换。", color = color.error)
            }
            if (work != null) Text("这段对话的生成将停止。")
        }
    }
    deleteMsg?.let { message ->
        Sheet(
            title = "删除这条消息？",
            close = { deleteMsg = null },
            action = "删除",
            accept = {
                vm.engine.delete(chat.id, message)
                deleteMsg = null
            },
        ) {
            Text("删除后无法恢复。")
        }
    }
    if (deleteChatConfirm) {
        Sheet(
            title = "删除这段对话？",
            close = { deleteChatConfirm = false },
            action = "删除",
            accept = {
                vm.engine.deleteChat(chat.id)
                deleteChatConfirm = false
                vm.newChat(owner.id)
            },
        ) {
            Text("该会话的全部聊天记录与摘要将被清除，无法恢复。")
        }
    }
}

@Composable
fun AssistantAvatarBadge(assistant: Assistant, size: androidx.compose.ui.unit.Dp) {
    val scheme = MaterialTheme.colorScheme
    val tokens = LocalNyxTokens.current
    Surface(
        shape = CircleShape,
        color = scheme.primaryContainer,
        border = BorderStroke(1.5.dp, tokens.lavender.copy(alpha = 0.85f)),
        modifier = Modifier.size(size),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (assistant.portrait != null) {
                val app = LocalContext.current.applicationContext as NyxApp
                AsyncImage(model = app.pictures.file(assistant.portrait), contentDescription = assistant.name,
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().clip(CircleShape))
            } else {
                Text(
                    nameInitial(assistant.name),
                    fontSize = (size.value * 0.44f).let { androidx.compose.ui.unit.TextUnit(it, androidx.compose.ui.unit.TextUnitType.Sp) },
                    color = scheme.onPrimaryContainer,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun SummarySheet(
    vm: Workspace,
    chat: Chat,
    o: Options,
    idle: Boolean,
    messages: List<HistoryItem>,
    close: () -> Unit,
) {
    val candidates = remember(messages, chat.through, chat.boundary) { chat.summaryCandidates(messages) }
    var confirmDelete by remember(chat.summary, chat.through) { mutableStateOf(false) }
    var text by remember(chat.summary) { mutableStateOf(chat.summary) }
    var keep by remember { mutableStateOf("2") }
    var focus by remember { mutableStateOf("") }
    val count = keep.toIntOrNull()
    val compressCount = if (count == null) 0 else (candidates.size - count).coerceAtLeast(0)
    val dirty = text != chat.summary
    if (confirmDelete) Sheet("删除当前摘要？", { confirmDelete = false }, "确认删除", {
        vm.engine.editSummary(chat.id, "", chat)
        close()
    }) {
        Text("原始消息会保留。下次发送将重新使用当前服务商上下文范围内的历史，仍遵循助手的历史条数限制。")
    }
    NyxBottomSheet(onDismissRequest = close) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(NyxIcons.Compress, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text("对话摘要", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                CapabilityTag("${messages.size} 条消息", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (chat.summary.isNotEmpty()) {
                Field("已压缩至第 ${chat.through} 条", text, true) { text = it }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = idle && dirty && text.isNotBlank(),
                        onClick = { vm.engine.editSummary(chat.id, text, chat); close() },
                        modifier = Modifier.weight(1f),
                    ) { Text("保存修改") }
                    OutlinedButton(
                        enabled = idle,
                        onClick = { confirmDelete = true },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.weight(1f),
                    ) { Text("删除摘要") }
                }
                HorizontalDivider(color = LocalNyxTokens.current.cardBorder)
            }
            Text("将调用当前聊天模型，可能产生费用。原始消息仍保留在本地。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Field("保留最近消息条数", keep) { keep = it.filter(Char::isDigit).take(5) }
            Field("摘要重点（可选）", focus, true) { focus = it }
            val preview = when {
                dirty -> "请先保存摘要修改，或还原后再压缩。"
                count == null -> "请填写保留条数，填 0 表示全部压缩。"
                candidates.isEmpty() -> "当前没有可压缩的新消息。"
                compressCount == 0 -> "当前有 ${candidates.size} 条可压缩消息，请减少保留条数。"
                else -> "本次压缩 $compressCount 条，至第 ${candidates[compressCount - 1].seq} 条，保留最近 $count 条。"
            }
            Text(preview, style = MaterialTheme.typography.bodyMedium)
            Button(
                enabled = idle && !dirty && compressCount > 0,
                onClick = {
                    vm.engine.compress(chat, o, count ?: return@Button, focus, candidates.map { it.id })
                    close()
                },
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().height(46.dp),
            ) {
                Text("开始压缩")
            }
        }
    }
}

fun copyText(context: Context, body: String): Boolean {
    try {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("NyxChat", body))
        return true
    } catch (_: RuntimeException) {
        (context.applicationContext as NyxApp).report("复制失败，请选取较短的文字后重试")
        return false
    }
}

private fun shareText(context: Context, body: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body)
    try { context.startActivity(Intent.createChooser(send, "分享消息")) }
    catch (_: RuntimeException) { (context.applicationContext as NyxApp).report("无法分享，请导出为 Markdown") }
}

@Composable
private fun SelectMessageText(body: String, close: () -> Unit) {
    val context = LocalContext.current
    var field by remember(body) { mutableStateOf(TextFieldValue(body)) }
    val range = field.selection
    Sheet("选取原文", close) {
        Text("长按并拖动手柄选择文字。原文包含 Markdown 标记。", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(field, { next -> field = field.copy(selection = next.selection) },
            readOnly = true, modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 10)
        Text(if (range.collapsed) "尚未选中文字" else "已选择 ${range.length} 个字符",
            style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton({ field = field.copy(selection = androidx.compose.ui.text.TextRange(0, body.length)) }) {
                Text("全选原文")
            }
            TextButton({ copyText(context, field.getSelectedText().text) }, enabled = !range.collapsed) {
                Text("复制选区")
            }
            TextButton({ shareText(context, field.getSelectedText().text) }, enabled = !range.collapsed) {
                Text("分享选区")
            }
        }
    }
}

@Composable
private fun CompactActionIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(30.dp)
            .semantics { contentDescription = label },
    ) {
        Icon(icon, contentDescription = label, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(15.dp))
    }
}

@Composable
private fun Bubble(
    m: Message,
    receiving: Boolean,
    numbers: List<NumberedImage>,
    options: Options,
    font: androidx.compose.ui.text.font.FontFamily?,
    usage: () -> Unit,
    ocr: (String) -> Unit,
    owner: Assistant,
    pictures: Pictures,
    latest: Boolean,
    found: Boolean,
    onRewind: () -> Unit,
    retry: (() -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    val me = m.role == USER
    val scheme = MaterialTheme.colorScheme
    val tokens = LocalNyxTokens.current
    val context = LocalContext.current
    var preview by remember { mutableStateOf<File?>(null) }
    var more by remember { mutableStateOf(false) }
    val sources = remember(m.sources) { m.references() }
    var sourceNumber by remember(m.id, m.sources) { mutableIntStateOf(0) }
    if (sourceNumber in 1..sources.size) {
        Sheet("来源 $sourceNumber", { sourceNumber = 0 }) {
            SourceList(sources, sourceNumber)
        }
    }
    var selecting by remember(m.id) { mutableStateOf(false) }
    if (selecting) SelectMessageText(m.body) { selecting = false }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (me) Alignment.End else Alignment.Start,
    ) {
        if (me && options.showUser == true) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(options.nickname.orEmpty().ifBlank { "我" }, style = MaterialTheme.typography.labelLarge)
                if (options.myPortrait != null) AsyncImage(pictures.file(options.myPortrait), "我的头像",
                    Modifier.size(24.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                else if (!options.avatar.isNullOrBlank()) Text(options.avatar)
            }
        }
        if (!me) {
            val assistant = options.identity != "model"
            val model = options.identity != "assistant"
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(bottom = 6.dp, start = 2.dp)) {
                if (assistant && options.showAvatar != false) AssistantAvatarBadge(owner, 22.dp)
                if (assistant) Text(owner.name, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                if (model && options.modelIcon != false) {
                    val icon = remember(m.source) { brandIcon(m.source.substringAfter(" · ")) ?: brandIcon(m.source) }
                    if (icon != null) BrandImage(icon, m.source, 20.dp)
                    else Icon(NyxIcons.ModelNodes, "模型图标", Modifier.size(18.dp))
                }
                if (model && options.showModel != false && m.source.isNotBlank()) {
                    Text(if (assistant) "· ${m.source}" else m.source, color = scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        val bubbles = options.bubbles != false
        val split = bubbles && options.splitParagraphs == true && m.status != RUNNING
        val streaming = !me && m.status == RUNNING
        val steps = remember(m.trace) { m.steps() }
        val parts = remember(m.body, split) {
            if (split) m.body.paragraphs() else listOf(m.body)
        }
        parts.forEachIndexed { index, body ->
            if (index > 0) Spacer(Modifier.height(6.dp))
            val bubbleAlpha = (options.bubbleOpacity ?: 100) / 100f
            val baseFill = if (me) tokens.userBubbleBg else tokens.glassSurfaceStrong
            ReadingSurface(
                tall = remember(body) { body.needsSlices() },
                color = if (!bubbles) Color.Transparent else baseFill.copy(alpha = (baseFill.alpha * bubbleAlpha).coerceIn(0f, 1f)),
                shape = RoundedCornerShape(
                    topStart = 20.dp,
                    topEnd = 20.dp,
                    bottomStart = if (me) 20.dp else 6.dp,
                    bottomEnd = if (me) 6.dp else 20.dp,
                ),
                border = when {
                    found -> BorderStroke(2.dp, scheme.primary)
                    !bubbles -> null
                    me -> BorderStroke(1.dp, tokens.lavender.copy(alpha = 0.72f))
                    else -> BorderStroke(1.dp, glassBorderBrush(tokens))
                },
                shadowElevation = if (bubbles && !tokens.isDark) 2.dp else 0.dp,
                modifier = Modifier.widthIn(max = 680.dp),
            ) {
                Column(
                    modifier = if (bubbles) Modifier.padding(horizontal = 14.dp, vertical = 12.dp) else Modifier.padding(4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (index == 0 && m.imageReview == true) {
                        Text("图号已变化，请先编辑提问并核对改图参考。", color = scheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    if (index == 0) Attachments(m.pasted, m.media, pictures)
                    if (index == 0 && m.pictures.isNotEmpty()) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            numbers.forEach { numbered ->
                                val photo = pictures.file(numbered.file)
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    AsyncImage(
                                        model = photo,
                                        contentDescription = "查看图片",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(96.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .border(1.dp, tokens.cardBorder, RoundedCornerShape(14.dp))
                                            .clickable { preview = photo },
                                    )
                                    Text("图 ${numbered.number}", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                    if (index == 0 && !me) ReplySteps(m, steps, options, receiving)
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                        androidx.compose.ui.unit.Density(density.density, density.fontScale * (options.fontScale ?: 100) / 100f)) {
                        if (body.isNotEmpty() || parts.size > 1) {
                            if (me) {
                                val styled = remember(body, options.highlightQuotes) {
                                    AnnotatedString(body).markQuotes(options.highlightQuotes == true)
                                }
                                ReadingText(styled, font, if (bubbles) scheme.onPrimaryContainer else scheme.onSurface)
                            } else {
                                Markdown(body, options.highlightQuotes == true, font, sources.size,
                                    streaming = streaming, cursor = streaming && !receiving && !steps.hasActiveTool()
                                ) { sourceNumber = it }
                            }
                        }
                    }
                    if (index == parts.lastIndex) MessageSources(sources)
                    if (index == parts.lastIndex && m.error.isNotEmpty()) {
                        Text(m.error, color = scheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        if (streaming) return@Column
        val details = listOfNotNull(
            m.sentAt?.takeIf { options.showTime == true }?.let { android.text.format.DateFormat.format("MM-dd HH:mm", it).toString() },
            m.tokens?.takeIf { options.showTokens == true }?.let { "$it Token" }
        )
        if (details.isNotEmpty()) Text(details.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        // Compact icon action row underneath bubble
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 2.dp),
        ) {
            if (m.body.isNotEmpty()) {
                CompactActionIcon(NyxIcons.Copy, "复制") { copyText(context, m.body) }
                CompactActionIcon(NyxIcons.Share, "分享文字") { shareText(context, m.body) }
                if (!me && m.status == COMPLETE) PreviewButton(m.body, ReadMode.PAGE, icon = true)
                if (!me && m.status == COMPLETE) CompactActionIcon(NyxIcons.ChartStats, "回答用量", usage)
            }
            if (me) {
                CompactActionIcon(
                    icon = if (latest) NyxIcons.Edit else NyxIcons.Rewind,
                    label = if (latest) "编辑" else "↩ 返回",
                    onClick = onRewind,
                )
            }
            if (retry != null) {
                CompactActionIcon(NyxIcons.Refresh, if (m.status == COMPLETE && !me) "重新生成" else "重试", retry)
            }
            if (onDelete != null || (m.status != RUNNING && m.body.isNotEmpty())) {
                Box {
                    CompactActionIcon(NyxIcons.MoreVert, "更多操作") { more = true }
                    DropdownMenu(
                        expanded = more,
                        onDismissRequest = { more = false },
                        containerColor = tokens.glassSheetBg,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        if (m.body.isNotEmpty()) DropdownMenuItem(
                            text = { Text("选取原文") },
                            leadingIcon = { Icon(NyxIcons.Copy, null, modifier = Modifier.size(16.dp)) },
                            onClick = { more = false; selecting = true },
                        )
                        if (onDelete != null) DropdownMenuItem(
                            text = { Text("删除消息", color = scheme.error) },
                            leadingIcon = { Icon(NyxIcons.Delete, null, tint = scheme.error, modifier = Modifier.size(16.dp)) },
                            onClick = { more = false; onDelete() },
                        )
                    }
                }
            }
        }
    }

    preview?.let { photo ->
        Dialog(
            onDismissRequest = { preview = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xF009080E))
                    .clickable { preview = null }
                    .padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = photo,
                    contentDescription = "图片预览",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button({ preview = null; ocr(photo.name) }) { Text("识别文字") }
                    SavePhoto(photo)
                }
                Surface(
                    onClick = { preview = null },
                    shape = CircleShape,
                    color = Color(0xAA1D1B24),
                    modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(NyxIcons.Close, contentDescription = "关闭", tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SavePhoto(photo: File) {
    val save = LocalSaveFile.current
    Button({ save(SaveFile.Photo(photo)) }) { Text("保存图片") }
}
