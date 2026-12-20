package io.nyxchat.android

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

private fun greetingForNow(): String = when (LocalTime.now().hour) {
    in 5..11 -> "早安，开启高效一天"
    in 12..13 -> "午安，稍作休息"
    in 14..18 -> "下午好，保持专注"
    in 19..22 -> "晚上好，轻松聊聊"
    else -> "夜深了，注意休息"
}

internal fun dayGroupLabel(updatedMillis: Long, today: LocalDate, zone: ZoneId): String {
    val date = Instant.ofEpochMilli(updatedMillis).atZone(zone).toLocalDate()
    return when {
        date == today -> "今天"
        date == today.minusDays(1) -> "昨天"
        else -> "更早"
    }
}

@Composable
fun DrawerContent(vm: Workspace, open: Boolean, closeDrawer: () -> Unit) {
    ModalDrawerSheet(
        drawerContainerColor = LocalNyxTokens.current.glassSheetBg,
        drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
        modifier = Modifier.widthIn(max = 316.dp).fillMaxHeight(),
    ) {
        HistoryContent(vm, open, fullPage = false, closeDrawer)
    }
}

@Composable
internal fun HistoryContent(vm: Workspace, open: Boolean, fullPage: Boolean, closeDrawer: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val tokens = LocalNyxTokens.current
    val owners by vm.assistants.collectAsState()
    val active by vm.engine.active.collectAsState()
    val options by vm.options.collectAsState()
    val allChats by remember { vm.dao.chats() }.collectAsState(emptyList())
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var showAssistantSwitcher by remember(vm.approvalRoute) { mutableStateOf(false) }

    val currentAssistant = owners.find { it.id == vm.initial.assistant } ?: owners.firstOrNull()
    var localOnly by rememberSaveable { mutableStateOf(false) }
    var byCreation by rememberSaveable { mutableStateOf(false) }
    var relevance by rememberSaveable { mutableStateOf(false) }
    var menu by remember(vm.approvalRoute) { mutableStateOf(false) }
    val preselected = remember { vm.historySelection.takeIf { fullPage } }
    var managing by remember(open, vm.initial.assistant) { mutableStateOf(preselected != null) }
    var selected by remember(open, vm.initial.assistant, localOnly) { mutableStateOf(preselected?.let { mapOf(it) }.orEmpty()) }
    var confirm by remember(open, vm.initial.assistant, localOnly, managing) { mutableStateOf(false) }
    val ownerId = vm.initial.assistant.takeIf { localOnly }
    val chats = remember(allChats, ownerId, byCreation) {
        allChats.filter { ownerId == null || it.assistant == ownerId }
            .sortedWith(compareByDescending<Chat> { it.pinned == true }
                .thenByDescending { if (byCreation) it.created ?: it.updated else it.updated })
    }
    val matches = if (!open || query.isBlank()) emptyList() else key(query, ownerId, relevance) {
        val owner = ownerId
        val term = query.trim()
        val rank = relevance
        remember { vm.dao.search(term, owner, rank).onStart { delay(180) } }.collectAsState(initial = null).value
    }
    val searchHits = remember(chats, matches) {
        if (matches.isNullOrEmpty()) emptyList() else {
            val lookup = chats.associateBy { it.id }
            matches.mapNotNull { m -> lookup[m.chat]?.let { it to m } }
        }
    }
    val calendar by produceState(ZoneId.systemDefault().let { LocalDate.now(it) to it }, open) {
        while (open) {
            val zone = ZoneId.systemDefault()
            value = LocalDate.now(zone) to zone
            delay(60_000)
        }
    }
    val (today, zone) = calendar
    val listState = rememberLazyListState()
    LaunchedEffect(query, ownerId, relevance, byCreation) {
        if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0)
            listState.scrollToItem(0)
    }
    val groupedChats = remember(chats, today, zone, byCreation) {
        val buckets = linkedMapOf<String, MutableList<Chat>>()
        chats.forEach { c ->
            val label = if (c.pinned == true) "置顶" else dayGroupLabel(if (byCreation) c.created ?: c.updated else c.updated, today, zone)
            buckets.getOrPut(label) { mutableListOf() }.add(c)
        }
        buckets.toList()
    }

    var profile by rememberSaveable { mutableStateOf(false) }
    var actionChat by remember(open) { mutableStateOf<Chat?>(null) }
    actionChat?.let { chat ->
        HistoryActions(vm, chat, onSelect = {
            if (fullPage) {
                managing = true
                selected = mapOf(chat.id to chat.assistant)
                query = ""
                showSearch = false
            } else {
                closeDrawer()
                vm.openHistory(chat)
            }
        }) { actionChat = null }
    }
    if (profile && open) ProfileDialog(vm, options) { profile = false }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (!fullPage) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp)).clickable { profile = true }.testTag("profile")
                .padding(vertical = 10.dp)) {
                UserPortrait(vm, options)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(options.nickname.orEmpty().ifBlank { "Nyx" }, maxLines = 1, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(greetingForNow(), color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable {
                    closeDrawer()
                    vm.openHistory()
                }.heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(NyxIcons.HistoryClock, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("聊天历史", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Icon(NyxIcons.ChevronRight, null, tint = tokens.mutedText)
            }
        } else {
            TopBackBar(if (localOnly) "当前助手" else "聊天历史", onBack = vm::navigateBack, trailing = {
                Box {
                    IconButton({ menu = true }) { Icon(NyxIcons.MoreVert, "历史管理") }
                    DropdownMenu(menu, { menu = false }, containerColor = tokens.glassSheetBg, shape = RoundedCornerShape(16.dp)) {
                        DropdownMenuItem({ Text(if (localOnly) "显示全部助手" else "只看当前助手") },
                            { localOnly = !localOnly; menu = false })
                        DropdownMenuItem({ Text(if (byCreation) "按更新时间排序" else "按创建时间排序") },
                            { byCreation = !byCreation; menu = false })
                        DropdownMenuItem({ Text(if (relevance) "搜索按时间排序" else "搜索按相关度排序") },
                            { relevance = !relevance; menu = false })
                        DropdownMenuItem({ Text("批量管理") }, {
                            selected = emptyMap(); managing = true; query = ""; showSearch = false; menu = false
                        })
                    }
                }
                Surface(
                    onClick = {
                        managing = false
                        showSearch = !showSearch
                        if (!showSearch) query = ""
                    },
                    shape = CircleShape,
                    color = if (showSearch) tokens.lavender else tokens.glassSurfaceStrong,
                    border = BorderStroke(1.dp, glassBorderBrush(tokens)),
                    modifier = Modifier.size(34.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (showSearch) NyxIcons.Close else NyxIcons.Search,
                            contentDescription = "搜索历史",
                            tint = if (showSearch) tokens.onLavender else scheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            })
        }

        if (managing) {
            androidx.activity.compose.BackHandler { managing = false }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton({ selected = chats.associate { it.id to it.assistant } }) { Text("全选") }
                TextButton({ confirm = true }, enabled = selected.isNotEmpty()) { Text("删除 ${selected.size}") }
                TextButton({ managing = false }) { Text("完成") }
            }
        }
        if (confirm) Sheet("删除 ${selected.size} 段对话？", { confirm = false }, "删除", {
            val batch = selected
            vm.engine.removeChats(batch) {
                if (vm.initial.id in batch) vm.newChat()
            }
            managing = false
            confirm = false
        }) {
            Text(if (localOnly) "仅删除当前助手「${currentAssistant?.name.orEmpty()}」的所选对话。"
                else "所选对话来自 ${selected.values.distinct().size} 个助手。")
            Text("所选对话的生成将停止，消息和草稿将被删除，无法撤销。")
        }
        if (showSearch) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = query,
                enabled = open,
                onValueChange = { query = it.take(1000) },
                placeholder = { Text("搜索聊天内容…") },
                singleLine = true,
                shape = RoundedCornerShape(50),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = tokens.glassSurfaceStrong,
                    unfocusedContainerColor = tokens.glassSurfaceStrong,
                    focusedBorderColor = tokens.lavender,
                    unfocusedBorderColor = tokens.cardBorder,
                ),
                modifier = Modifier.fillMaxWidth().testTag("history-query"),
            )
        }

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = tokens.cardBorder)
        Spacer(Modifier.height(6.dp))

        // Time-grouped chat list / search results
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag(if (fullPage) "history-list" else "drawer-list"),
            contentPadding = PaddingValues(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (query.isBlank()) {
                if (chats.isEmpty()) {
                    item {
                        Text(
                            "还没有历史对话",
                            color = scheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(vertical = 24.dp, horizontal = 8.dp),
                        )
                    }
                } else {
                    groupedChats.forEach { (label, list) ->
                        item(key = "hdr_$label") {
                            Text(
                                label,
                                color = if (label == "今天") scheme.primary else scheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 2.dp),
                            )
                        }
                        items(list, key = { it.id }) { chat ->
                            val isCurrent = chat.id == vm.initial.id
                            val isRunning = chat.id in active
                            val hasDraft = chat.draft.isNotEmpty() || chat.hasAttachments()
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (isCurrent) tokens.glassTint else Color.Transparent,
                                border = if (isCurrent) BorderStroke(1.dp, tokens.lavender.copy(alpha = 0.7f)) else null,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.combinedClickable(
                                        onClick = {
                                            if (managing) selected = if (chat.id in selected) selected - chat.id
                                                else selected + (chat.id to chat.assistant)
                                            else { vm.open(chat); closeDrawer() }
                                        },
                                        onLongClickLabel = "对话操作",
                                        onLongClick = { actionChat = chat },
                                    ).heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (managing) Checkbox(chat.id in selected, null)
                                    if (fullPage && !localOnly) {
                                        owners.find { it.id == chat.assistant }?.let { AssistantAvatarBadge(it, 28.dp) }
                                        Spacer(Modifier.width(10.dp))
                                    }
                                    if (isRunning) {
                                        Box(
                                            Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(scheme.primary)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Text(
                                        chat.label(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isCurrent) scheme.onPrimaryContainer else scheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (isRunning) {
                                        Spacer(Modifier.width(6.dp))
                                        Surface(
                                            onClick = { vm.engine.stop(chat.id) },
                                            shape = RoundedCornerShape(50),
                                            color = tokens.softErrorBg,
                                        ) {
                                            Text(
                                                "停止",
                                                color = tokens.softErrorFg,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Medium,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                            )
                                        }
                                    } else if (hasDraft) {
                                        Spacer(Modifier.width(6.dp))
                                        CapabilityTag("草稿", tokens.glassTint, scheme.primary)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                if (matches == null) {
                    item { Text("正在搜索…", style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 24.dp, horizontal = 8.dp)) }
                } else if (searchHits.isEmpty()) {
                    item {
                        Text(
                            "没有找到匹配的消息",
                            color = scheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(vertical = 24.dp, horizontal = 8.dp),
                        )
                    }
                } else {
                    items(searchHits, key = { (_, msg) -> msg.id }) { (chat, msg) ->
                        Surface(
                            onClick = { vm.open(chat, msg.id); closeDrawer() },
                            shape = RoundedCornerShape(14.dp),
                            color = scheme.surface,
                            border = BorderStroke(1.dp, tokens.cardBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    chat.label(),
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    msg.preview.replace('\n', ' '),
                                    color = scheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (!fullPage) {
            HorizontalDivider(color = tokens.cardBorder)
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    onClick = { showAssistantSwitcher = true },
                    shape = RoundedCornerShape(50),
                    color = tokens.glassSurfaceStrong,
                    border = BorderStroke(1.dp, glassBorderBrush(tokens)),
                    shadowElevation = if (tokens.isDark) 0.dp else 2.dp,
                    modifier = Modifier.fillMaxWidth(0.618f).height(46.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(NyxIcons.ThinkingSpark, null, tint = scheme.primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            currentAssistant?.name ?: "Nyx",
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(NyxIcons.ChevronDown, "切换助手", tint = scheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        if (currentAssistant != null) {
                            AssistantAvatarBadge(currentAssistant, 30.dp)
                        }
                    }
                }

                Surface(
                    onClick = {
                        closeDrawer()
                        vm.page = Page.SETTINGS
                    },
                    shape = CircleShape,
                    color = tokens.lavender,
                    border = BorderStroke(1.dp, tokens.glassHighlightTop),
                    shadowElevation = if (tokens.isDark) 0.dp else 3.dp,
                    modifier = Modifier.size(46.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(NyxIcons.SettingsGear, contentDescription = "设置", tint = tokens.onLavender, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }

    if (showAssistantSwitcher) {
        NyxBottomSheet(onDismissRequest = { showAssistantSwitcher = false }) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("切换助手并新建对话", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        showAssistantSwitcher = false
                        closeDrawer()
                        vm.page = Page.ASSISTANTS
                    }) { Text("管理助手") }
                }
                LazyColumn(Modifier.weight(1f, fill = false).testTag("assistant-switcher"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(owners, key = { it.id }) { owner ->
                        val isCurrent = owner.id == currentAssistant?.id
                        Surface(
                            onClick = {
                                showAssistantSwitcher = false
                                closeDrawer()
                                vm.newChat(owner.id)
                            },
                            shape = RoundedCornerShape(16.dp),
                            color = if (isCurrent) scheme.primaryContainer.copy(alpha = 0.55f) else scheme.surface,
                            border = BorderStroke(1.dp, if (isCurrent) scheme.primary else tokens.cardBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                AssistantAvatarBadge(owner, 40.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(owner.name, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        owner.prompt.ifBlank { "暂无系统提示词" },
                                        color = scheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (isCurrent) CapabilityTag("当前", scheme.primaryContainer, scheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Settings(vm: Workspace) {
    val o by vm.options.collectAsState()
    val scheme = MaterialTheme.colorScheme
    val tokens = LocalNyxTokens.current

    Column(Modifier.fillMaxSize()) {
        TopBackBar("设置", onBack = { vm.navigateBack() })

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            @Composable fun link(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String,
                                 tint: Color = scheme.primary, bg: Color = scheme.primaryContainer,
                                 open: () -> Unit) {
                SettingGroupItem(icon, tint, bg, title, open)
            }
            SectionTitle("通用")
            SettingGroupCard {
                var themeMenu by remember { mutableStateOf(false) }
                val modes = listOf("跟随系统", "浅色", "深色")
                SettingGroupItem(NyxIcons.PhoneTheme, scheme.primary, scheme.primaryContainer, "颜色模式",
                    onClick = { themeMenu = true }, trailing = {
                        Box {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(modes.getOrElse(o.theme) { modes.first() }, style = MaterialTheme.typography.bodyMedium,
                                    color = scheme.onSurfaceVariant)
                                Icon(NyxIcons.ChevronDown, null, Modifier.size(18.dp))
                            }
                            DropdownMenu(themeMenu, onDismissRequest = { themeMenu = false }) {
                                modes.forEachIndexed { index, label ->
                                    DropdownMenuItem({ Text(label) }, {
                                        vm.app.edit { it.copy(theme = index) }
                                        themeMenu = false
                                    })
                                }
                            }
                        }
                    })
                link(NyxIcons.SettingsGear, "偏好设置") { vm.page = Page.PREFERENCES }
                link(NyxIcons.ThinkingSpark, "外观与阅读") { vm.openAppearance() }
                link(NyxIcons.AssistantFace, "助手管理") { vm.page = Page.ASSISTANTS }
            }

            SectionTitle("模型与服务")
            SettingGroupCard {
                link(NyxIcons.Plug, "模型服务商", tokens.blueFg, tokens.blueBg) { vm.page = Page.PROVIDERS }
                link(NyxIcons.ModelNodes, "默认模型与上下文", tokens.blueFg, tokens.blueBg) { vm.page = Page.DEFAULT_MODEL }
                link(NyxIcons.Globe, "联网搜索服务", tokens.blueFg, tokens.blueBg) { vm.openWeb() }
                link(NyxIcons.ExtensionPuzzle, "扩展与工具", tokens.blueFg, tokens.blueBg) { vm.openTools(vm.initial.assistant) }
            }

            SectionTitle("工作区与数据")
            SettingGroupCard {
                link(NyxIcons.WorkspaceCube, "工作区与文件", tokens.greenFg, tokens.greenBg) { vm.openWork() }
                link(NyxIcons.Terminal, "Linux 终端", tokens.greenFg, tokens.greenBg) { vm.openTerminal() }
                link(NyxIcons.HistoryClock, "长期记忆", tokens.greenFg, tokens.greenBg) { vm.memories(vm.initial.assistant) }
                link(NyxIcons.ChartStats, "使用统计", tokens.greenFg, tokens.greenBg) { vm.page = Page.STATS }
                link(NyxIcons.Folder, "备份与存储", tokens.greenFg, tokens.greenBg) { vm.page = Page.BACKUP }
            }
            SettingGroupCard {
                link(NyxIcons.Info, "关于 NyxChat", tokens.amberFg, tokens.amberBg) { vm.page = Page.ABOUT }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
fun PreferencesScreen(vm: Workspace) {
    var network by remember { mutableStateOf(false) }
    if (network) NetworkSheet(vm) { network = false }
    val o by vm.options.collectAsState()
    val scheme = MaterialTheme.colorScheme
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!it) vm.app.report("未授权通知，通知栏可能无法显示生成任务")
    }
    Column(Modifier.fillMaxSize()) {
        TopBackBar("偏好设置", onBack = { vm.navigateBack() })
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionTitle("后台任务与通知")
            Panel {
                Toggle("允许后台生成", o.background) { v ->
                    if (v && Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    vm.app.edit { it.copy(background = v) }
                }
                if (o.background) {
                    HorizontalDivider(color = LocalNyxTokens.current.cardBorder)
                    Toggle("回复完成时通知", o.notify) { v -> vm.app.edit { it.copy(notify = v) } }
                    BackgroundSettings(vm.app)
                } else {
                    Text(
                        "切到后台或锁屏将停止生成。",
                        color = scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            SectionTitle("输入与回复")
            Panel {
                PastePreference(vm, o.pasteLimit ?: DEFAULT_PASTE_LIMIT)
                Toggle("回车发送", o.enterSend == true) { v -> vm.app.edit { it.copy(enterSend = v) } }
                Toggle("自动跟随回复", o.followAnswer != false) { v -> vm.app.edit { it.copy(followAnswer = v) } }
                Toggle("发送历史思考内容", o.replayThought == true) { v -> vm.app.edit { it.copy(replayThought = v) } }
                Text("历史思考会发送给服务商，可能增加费用。", style = MaterialTheme.typography.bodySmall)
            }
            SectionTitle("阅读与网络")
            SettingRowCard(
                icon = NyxIcons.Globe,
                iconTint = scheme.onSurfaceVariant,
                iconBg = scheme.secondaryContainer,
                title = "代理与网络重试",
                onClick = { network = true },
            )
            SettingRowCard(
                icon = NyxIcons.PhoneTheme,
                iconTint = scheme.onSurfaceVariant,
                iconBg = scheme.secondaryContainer,
                title = "聊天外观与字体",
                onClick = { vm.openAppearance() },
            )
        }
    }
}

@Composable
fun DefaultModelScreen(vm: Workspace) {
    val o by vm.options.collectAsState()
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        TopBackBar("默认模型与上下文", onBack = { vm.navigateBack() })
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionTitle("全局默认模型")
            Panel {
                ModelChoice(vm, o.global, "选择聊天模型", allowClear = false) { id ->
                    vm.app.edit { it.copy(global = id) }
                }
            }

            SectionTitle("标题、图片识别与记忆")
            Panel {
                Text("快速模型")
                ModelChoice(vm, o.quickModel, "跟随聊天模型") { id -> vm.app.edit { it.copy(quickModel = id) } }
                Toggle("首轮回复后自动生成标题", o.autoTitle == true) { v -> vm.app.edit { it.copy(autoTitle = v) } }
                Text("首轮节选会发给快速模型，可能额外计费。", style = MaterialTheme.typography.bodySmall)
                UtilityPrompt("标题提示词", o.titlePrompt, TITLE_PROMPT) { p -> vm.app.edit { it.copy(titlePrompt = p) } }
                HorizontalDivider()
                Text("记忆整理模型")
                ModelChoice(vm, o.memoryModel, "跟随聊天模型") { id -> vm.app.edit { it.copy(memoryModel = id) } }
                Text("会发送待整理文字和记忆标题，可能额外计费。", style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                Text("图片文字识别模型")
                ModelChoice(vm, o.ocrModel, "跟随聊天模型") { id -> vm.app.edit { it.copy(ocrModel = id) } }
                UtilityPrompt("识别提示词", o.ocrPrompt, OCR_PROMPT) { p -> vm.app.edit { it.copy(ocrPrompt = p) } }
            }
            SectionTitle("聊天绘图")
            Panel {
                Text("默认生图模型")
                ModelChoice(vm, o.imageModel, "未设置", drawing = true) { id -> vm.app.edit { it.copy(imageModel = id) } }
                Text("需支持 OpenAI Images，并在助手中启用绘图。", style = MaterialTheme.typography.bodySmall)
            }
            SectionTitle("上下文与自动压缩")
            Panel {
                Toggle("切换服务商时继承上下文", o.inherit) { v -> vm.app.edit { it.copy(inherit = v) } }
                HorizontalDivider(color = LocalNyxTokens.current.cardBorder)
                Toggle("自动压缩对话", o.auto) { v -> vm.app.edit { it.copy(auto = v) } }
                if (o.auto) {
                    var threshold by remember(o.threshold) { mutableFloatStateOf(o.threshold.toFloat()) }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "使用窗口的 ${threshold.toInt()}% 后由当前模型压缩",
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.primary,
                    )
                    NyxSlider(
                        value = threshold,
                        onValueChange = { threshold = it },
                        valueRange = 10f..100f,
                        steps = 17,
                        onValueChangeFinished = { vm.app.edit { it.copy(threshold = threshold.toInt()) } },
                    )
                }
            }
        }
    }
}

@Composable
fun AssistantsListScreen(vm: Workspace) {
    val owners by vm.assistants.collectAsState()
    val scheme = MaterialTheme.colorScheme
    val tokens = LocalNyxTokens.current
    var query by rememberSaveable { mutableStateOf("") }
    var selectedTag by rememberSaveable { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf<Assistant?>(null) }
    var copyFrom by remember { mutableStateOf<String?>(null) }
    var createDraft by remember { mutableStateOf<Assistant?>(null) }

    val tags = remember(owners) { (listOf("日常", "编程", "写作") + owners.map(::assistantTag)).distinct() }
    val filtered = remember(owners, query, selectedTag) { owners.findAssistants(query, selectedTag) }
    val listState = rememberLazyListState()
    LaunchedEffect(tags) { if (selectedTag !in tags) selectedTag = null }
    LaunchedEffect(query, selectedTag) { listState.scrollToItem(0) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current

    Column(Modifier.fillMaxSize()) {
        TopBackBar("助手管理", onBack = vm::navigateBack, trailing = {
            IconButton(onClick = { focus.clearFocus(); createDraft = Assistant() }) {
                Icon(NyxIcons.Plus, contentDescription = "新建助手", modifier = Modifier.size(22.dp))
            }
        })
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索助手") },
                trailingIcon = if (query.isBlank()) null else {
                    { IconButton({ query = "" }) { Icon(NyxIcons.Close, "清空助手搜索") } }
                },
                leadingIcon = { Icon(NyxIcons.Search, null, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                shape = RoundedCornerShape(50),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = tokens.glassSurfaceStrong,
                    unfocusedContainerColor = tokens.glassSurfaceStrong,
                    focusedBorderColor = tokens.lavender,
                    unfocusedBorderColor = tokens.cardBorder,
                ),
                modifier = Modifier.fillMaxWidth().testTag("assistant-search"),
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                (listOf<String?>(null) + tags).forEach { tag ->
                    val active = selectedTag == tag
                    Surface(
                        onClick = { focus.clearFocus(); selectedTag = tag },
                        shape = RoundedCornerShape(50),
                        color = if (active) tokens.lavender else tokens.glassSurfaceStrong,
                        border = BorderStroke(1.dp, if (active) tokens.lavender else tokens.cardBorder),
                    ) {
                        Text(
                            if (tag == "全部") "标签 · 全部" else tag ?: "全部",
                            color = if (active) tokens.onLavender else scheme.onSurface,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        if (filtered.isEmpty()) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("没有匹配的助手", color = scheme.onSurfaceVariant)
                TextButton({ focus.clearFocus(); query = ""; selectedTag = null }) { Text("清除筛选") }
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("assistant-list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(filtered, key = { it.id }) { owner ->
                var menuOpen by remember { mutableStateOf(false) }
                val tag = assistantTag(owner)
                Surface(
                    onClick = { vm.openAssistant(owner.id) },
                    shape = RoundedCornerShape(22.dp),
                    color = tokens.glassSurfaceStrong,
                    border = BorderStroke(1.dp, glassBorderBrush(tokens)),
                    shadowElevation = if (tokens.isDark) 0.dp else 2.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AssistantAvatarBadge(owner, 46.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(owner.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                CapabilityTag(if (owner.stream) "流式" else "非流式", tokens.greenBg, tokens.greenFg)
                                CapabilityTag(tag, scheme.primaryContainer, scheme.primary)
                            }
                        }
                        Box {
                            IconButton(onClick = { focus.clearFocus(); menuOpen = true }, modifier = Modifier.testTag("assistant-menu-${owner.id}")) {
                                Icon(NyxIcons.MoreVert, contentDescription = "助手操作", tint = scheme.onSurfaceVariant)
                            }
                            DropdownMenu(
                                expanded = menuOpen,
                                onDismissRequest = { menuOpen = false },
                                containerColor = scheme.surfaceContainerHigh,
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                DropdownMenuItem(
                                    text = { Text("开始新对话") },
                                    onClick = { menuOpen = false; vm.newChat(owner.id) },
                                )
                                DropdownMenuItem(text = { Text("复制助手") }, onClick = {
                                    menuOpen = false
                                    copyFrom = owner.id
                                    createDraft = owner.copy(id = uid(), name = owner.name + " 副本", memory = null, memoryTools = null, autoMemory = null, memoryEpoch = null, drawing = null)
                                })
                                if (owner.id != "main") DropdownMenuItem(text = { Text("删除助手", color = scheme.error) },
                                    onClick = { menuOpen = false; remove = owner })
                                DropdownMenuItem(
                                    text = { Text("详细配置") },
                                    onClick = { menuOpen = false; vm.openAssistant(owner.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    remove?.let { a ->
        Sheet("删除「${a.name}」？", { remove = null }, "删除", {
            remove = null
            vm.engine.removeAssistant(a.id, a) {
                if (vm.initial.assistant == a.id) {
                    vm.engine.phone.revoke()
                    vm.initial = Chat(assistant = "main")
                    vm.focus = null
                }
            }
        }) {
            Text("此助手的私有记忆会一并删除。原对话和草稿将移交给默认助手，继续聊天时使用默认助手的设置。请先停止该助手的生成。")
        }
    }
    createDraft?.let { draft ->
        AssistantBasicEditorSheet(
            vm = vm,
            initial = draft,
            title = if (copyFrom != null) "复制助手" else "新建助手",
            copyFrom = copyFrom,
            onSave = { selectedTag = null; query = "" },
            onDismiss = { createDraft = null; copyFrom = null },
        )
    }
}

@Composable
fun AssistantDetailScreen(vm: Workspace) {
    val owners by vm.assistants.collectAsState()
    val owner = owners.find { it.id == vm.editingAssistantId }
    if (owner == null) {
        TopBackBar("助手不可用", onBack = { vm.navigateBack() })
        return
    }
    val scheme = MaterialTheme.colorScheme
    var editBasic by remember { mutableStateOf(false) }
    var editPrompt by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        TopBackBar("", onBack = { vm.navigateBack() })

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(6.dp))
            AssistantAvatarBadge(owner, 84.dp)
            Spacer(Modifier.height(12.dp))
            Text(owner.name, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            CapabilityTag(assistantTag(owner), scheme.secondaryContainer, scheme.onSurface)
            Spacer(Modifier.height(12.dp))
            Spacer(Modifier.height(22.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingRowCard(
                    icon = NyxIcons.SettingsGear,
                    iconTint = LocalNyxTokens.current.blueFg,
                    iconBg = LocalNyxTokens.current.blueBg,
                    title = "基础设置",
                    onClick = { editBasic = true },
                )
                SettingRowCard(
                    icon = NyxIcons.ChatBubble,
                    iconTint = LocalNyxTokens.current.blueFg,
                    iconBg = LocalNyxTokens.current.blueBg,
                    title = "系统提示词",
                    onClick = { editPrompt = true },
                )

                Spacer(Modifier.height(4.dp))
                SettingRowCard(
                    icon = NyxIcons.ExtensionPuzzle,
                    iconTint = scheme.primary,
                    iconBg = scheme.primaryContainer,
                    title = "扩展功能",
                    onClick = { vm.openTools(owner.id, picking = true) },
                )
                SettingRowCard(
                    icon = NyxIcons.HistoryClock,
                    iconTint = scheme.primary,
                    iconBg = scheme.primaryContainer,
                    title = "长期记忆",
                    onClick = { vm.memories(owner.id) },
                )
            }

            Spacer(Modifier.height(20.dp))
            Button(
                onClick = { vm.newChat(owner.id) },
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().height(46.dp),
            ) {
                Text("开始新对话")
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (editBasic) {
        AssistantBasicEditorSheet(
            vm = vm,
            initial = owner,
            existing = true,
            title = "基础设置",
            onDismiss = { editBasic = false },
        )
    }
    if (editPrompt) {
        val original = remember(owner.id) { owner }
        var prompt by rememberSaveable(owner.id) { mutableStateOf(original.prompt) }
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { editPrompt = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                    TopBackBar("系统提示词", onBack = { editPrompt = false }, trailing = {
                        Button({
                            vm.engine.saveAssistant(original.copy(prompt = prompt), null, expected = original)
                            editPrompt = false
                        }) { Text("保存") }
                    })
                    OutlinedTextField(
                        value = prompt, onValueChange = { prompt = it },
                        placeholder = { Text("输入系统提示词") },
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(16.dp).testTag("assistant-prompt"),
                        shape = RoundedCornerShape(18.dp),
                        singleLine = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun AssistantBasicEditorSheet(
    vm: Workspace,
    initial: Assistant,
    title: String,
    copyFrom: String? = null,
    existing: Boolean = false,
    onSave: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val original = remember(initial.id) { initial }
    var a by remember(initial.id) { mutableStateOf(initial) }
    var copyMemory by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(initial.limit.toString()) }
    val imported = remember { mutableSetOf<String>() }
    DisposableEffect(Unit) {
        onDispose { imported.forEach { vm.app.pictures.file(it).delete() } }
    }
    val scope = rememberCoroutineScope()
    fun selectPortrait(load: suspend () -> String) {
        if (importing) return
        importing = true
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { load() }
                imported += saved
                a = a.copy(portrait = saved)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { vm.app.report(e.explain()) }
            finally { importing = false }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == "content") selectPortrait { vm.app.pictures.import(uri) }
    }
    var temperature by remember { mutableStateOf(a.temperature?.toString().orEmpty()) }
    var topP by remember { mutableStateOf(a.topP?.toString().orEmpty()) }
    var maximum by remember { mutableStateOf(a.maxTokens?.toString().orEmpty()) }
    Sheet(
        title = title,
        close = onDismiss,
        accept = {
            if (importing) vm.app.report("请等待头像处理完成")
            else try {
                val saved = a.withEditorValues(history, temperature, topP, maximum)
                saved.portrait?.let { imported.remove(it) }
                vm.engine.saveAssistant(saved, copyFrom.takeIf { copyMemory }, original.takeIf { existing })
                onSave()
                onDismiss()
            } catch (e: Problem) { vm.app.report(e.detail) }
        },
    ) {
        if (copyFrom != null) Toggle("复制私有记忆（默认仍关闭）", copyMemory) { copyMemory = it }
        Field("名称", a.name) { a = a.copy(name = it) }
        Field("分类标签（可选）", a.tag.orEmpty()) { a = a.copy(tag = it) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            AssistantAvatarBadge(a, 44.dp)
            TextButton({
                runCatching { pick.launch(arrayOf("image/*")) }
                    .onFailure { vm.app.report("没有可用的文件选择器") }
            }, enabled = !importing) { Text("选择图片") }
            if (a.portrait != null) TextButton({ a = a.copy(portrait = null) }) { Text("移除") }
        }
        if (importing) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("助手默认模型", style = MaterialTheme.typography.labelLarge)
        ModelChoice(vm, a.model, "跟随全局默认") { a = a.copy(model = it) }
        Toggle("启用聊天绘图", a.drawing == true) { a = a.copy(drawing = it) }
        if (a.drawing == true) {
            Text("助手生图模型")
            ModelChoice(vm, a.imageModel, "跟随全局生图模型", drawing = true) { a = a.copy(imageModel = it) }
            Text("确认后会发送提示词和参考图，可能额外计费。", style = MaterialTheme.typography.bodySmall)
        }
        Text("默认思考强度")
        EffortSlider(a.effort, false) { a = a.copy(effort = it) }
        Text("参数留空使用服务商默认值。", style = MaterialTheme.typography.bodySmall)
        Field("随机性 temperature（0–2）", temperature) { temperature = it }
        Field("采样范围 top_p（0–1）", topP) { topP = it }
        Field("最大输出 Token（正整数）", maximum) { maximum = it }
        Toggle("间隔 6 小时后提示模型当前时间", a.timeHint == true) { a = a.copy(timeHint = it) }
        Toggle("流式回复", a.stream) { a = a.copy(stream = it) }
        Field("历史条数，0 为不限", history) { history = it }
        if (history.trim().toIntOrNull()?.let { it >= 0 } != true)
            Text("历史条数需为非负整数", color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun UtilityPrompt(label: String, value: String?, fallback: String, save: (String?) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    TextButton({ editing = true }) { Text(label) }
    if (editing) {
        var text by remember { mutableStateOf(value ?: fallback) }
        Sheet(label, { editing = false }, accept = {
            save(text.trim().takeUnless { it.isBlank() || it == fallback })
            editing = false
        }) {
            Field(label, text, true) { text = it }
            TextButton({ text = fallback }) { Text("恢复默认") }
        }
    }
}

