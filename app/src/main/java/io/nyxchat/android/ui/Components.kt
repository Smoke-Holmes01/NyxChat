package io.nyxchat.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

fun glassBorderBrush(tokens: NyxTokens, emphasized: Boolean = false): Brush = Brush.linearGradient(
    colors = listOf(
        tokens.glassHighlightTop,
        if (emphasized) tokens.lavender else tokens.glassBorderTint,
        tokens.glassBorderBottom,
    ),
)

@Composable
fun NyxAmbientBackground(modifier: Modifier = Modifier) {
    val bg = MaterialTheme.colorScheme.background
    val tokens = LocalNyxTokens.current
    Canvas(modifier.background(bg)) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(tokens.ambientBlobA, Color.Transparent),
                center = Offset(size.width * 0.14f, size.height * 0.12f),
                radius = size.maxDimension * 0.56f,
            ),
            radius = size.maxDimension * 0.56f,
            center = Offset(size.width * 0.14f, size.height * 0.12f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(tokens.ambientBlobB, Color.Transparent),
                center = Offset(size.width * 0.88f, size.height * 0.82f),
                radius = size.maxDimension * 0.62f,
            ),
            radius = size.maxDimension * 0.62f,
            center = Offset(size.width * 0.88f, size.height * 0.82f),
        )
    }
}

@Composable
fun nyxSwitchColors(): SwitchColors {
    val tokens = LocalNyxTokens.current
    val scheme = MaterialTheme.colorScheme
    return SwitchDefaults.colors(
        checkedThumbColor = Color.White,
        checkedTrackColor = tokens.lavender,
        checkedBorderColor = tokens.lavender,
        uncheckedThumbColor = Color.White,
        uncheckedTrackColor = scheme.surfaceContainerHighest,
        uncheckedBorderColor = tokens.cardBorderStrong,
    )
}

@Composable
fun WipBadge(modifier: Modifier = Modifier, label: String = "正在开发") {
    val tokens = LocalNyxTokens.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(tokens.wipBg)
            .drawBehind {
                drawRoundRect(
                    color = tokens.wipBorder,
                    cornerRadius = CornerRadius(size.height / 2f, size.height / 2f),
                    style = Stroke(width = 2.2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)),
                )
            }
            .padding(horizontal = 8.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = tokens.wipFg, style = MaterialTheme.typography.labelSmall)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NyxBottomSheet(
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalNyxTokens.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = tokens.glassSheetBg,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 12.dp)
                    .size(width = 38.dp, height = 4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(tokens.cardBorderStrong),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(bottom = 16.dp),
            content = content,
        )
    }
}

@Composable
fun TopBackBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val tokens = LocalNyxTokens.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            onClick = onBack,
            shape = CircleShape,
            color = tokens.glassSurfaceStrong,
            border = BorderStroke(1.dp, glassBorderBrush(tokens)),
            shadowElevation = if (tokens.isDark) 0.dp else 2.dp,
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(NyxIcons.Back, contentDescription = "返回", modifier = Modifier.size(20.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        if (leading != null) {
            leading()
            Spacer(Modifier.width(10.dp))
        }
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            Row(verticalAlignment = Alignment.CenterVertically, content = trailing)
        }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier.padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
fun SettingGroupCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalNyxTokens.current
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = tokens.glassSurfaceStrong,
        border = BorderStroke(1.dp, glassBorderBrush(tokens)),
        shadowElevation = if (tokens.isDark) 0.dp else 1.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
fun SettingGroupItem(
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    wip: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val tokens = LocalNyxTokens.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(iconBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (wip) {
            Spacer(Modifier.width(8.dp))
            WipBadge()
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        } else {
            Spacer(Modifier.width(6.dp))
            Icon(
                NyxIcons.ChevronRight,
                contentDescription = null,
                tint = tokens.mutedText,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
fun SettingRowCard(
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
    title: String,
    subtitle: String? = null,
    wip: Boolean = false,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val tokens = LocalNyxTokens.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(22.dp),
        color = tokens.glassSurfaceStrong,
        border = BorderStroke(1.dp, glassBorderBrush(tokens)),
        shadowElevation = if (tokens.isDark) 0.dp else 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(iconBg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        subtitle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (wip) {
                Spacer(Modifier.width(8.dp))
                WipBadge()
            }
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            } else {
                Spacer(Modifier.width(6.dp))
                Icon(
                    NyxIcons.ChevronRight,
                    contentDescription = null,
                    tint = tokens.mutedText,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
fun CapabilityTag(
    label: String,
    containerColor: Color,
    contentColor: Color,
    maxLines: Int = Int.MAX_VALUE,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(containerColor)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = contentColor, style = MaterialTheme.typography.labelSmall,
            maxLines = maxLines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

fun Model.canTools(): Boolean? = tools ?: autoToolsValue()

fun formatContextWindow(window: Long): String = when {
    window < 0 -> "未知"
    window >= 1_000_000 && window % 1_000_000 == 0L -> "${window / 1_000_000}M"
    window >= 1_000 && window % 1_000 == 0L -> "${window / 1_000}K"
    else -> window.toString()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelCapabilitiesRow(model: Model) {
    val catalogRev by ModelRegistry.revision.collectAsState()
    val tokens = LocalNyxTokens.current
    val scheme = MaterialTheme.colorScheme
    val window = remember(model, catalogRev) { model.effectiveWindow() }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (model.isDrawing()) {
            CapabilityTag("绘图", tokens.blueBg, tokens.blueFg)
            return@FlowRow
        }
        if (!model.chatCandidate()) {
            CapabilityTag("其他", tokens.blueBg, tokens.blueFg)
            return@FlowRow
        }
        CapabilityTag("对话", tokens.blueBg, tokens.blueFg)
        model.output?.let { CapabilityTag(it.label, tokens.blueBg, tokens.blueFg) }
        if (model.canHear()) CapabilityTag("音频", tokens.greenBg, tokens.greenFg)
        if (model.canWatch()) CapabilityTag("视频", tokens.greenBg, tokens.greenFg)
        when (model.canSee()) {
            true -> CapabilityTag("文图 > 文", tokens.greenBg, tokens.greenFg)
            false -> CapabilityTag("文 > 文", tokens.greenBg, tokens.greenFg)
            null -> CapabilityTag("图?", tokens.wipBg, tokens.wipFg)
        }
        if (model.canReason() == true) CapabilityTag("推理", scheme.primaryContainer, scheme.primary)
        if (model.canTools() == true) CapabilityTag("工具", tokens.amberBg, tokens.amberFg)
        if (window > 0) CapabilityTag(formatContextWindow(window.toLong()), scheme.secondaryContainer, scheme.onSurfaceVariant)
    }
}

private sealed interface PickerEntry {
    val key: String

    data class Header(val provider: Provider, val count: Int, val collapsed: Boolean) : PickerEntry {
        override val key = "h_${provider.id}"
    }

    data class Item(val provider: Provider, val model: Model) : PickerEntry {
        override val key = "m_${model.id}"
    }
}

@Composable
fun ModelPickerSheet(
    providers: List<Provider>,
    models: List<Model>,
    selectedId: String?,
    allowClear: Boolean,
    clearLabel: String = "恢复默认",
    emptyMessage: String? = null,
    clearIssue: String? = null,
    modelIssue: (Model, Provider) -> String? = { _, _ -> null },
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalNyxTokens.current
    val scheme = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("model_picker", 0)
    var collapsed by remember { mutableStateOf(prefs.getStringSet("collapsed", emptySet()).orEmpty().toSet()) }
    fun collapse(id: String, hide: Boolean) {
        collapsed = if (hide) collapsed + id else collapsed - id
        prefs.edit().putStringSet("collapsed", collapsed).apply()
    }
    val byId = remember(providers) { providers.associateBy { it.id } }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val grouped = remember(providers, models, query) {
        val q = query.trim()
        val perProvider = models.groupBy { it.provider }
        providers.groupBy { if (it.managedNyx) NYX_PREFIX else it.id }.values.mapNotNull { channels ->
            val first = channels.first()
            val provider = if (first.managedNyx) first.copy(id = NYX_PREFIX, name = "NyxAI") else first
            val matched = channels.flatMap { perProvider[it.id].orEmpty() }.filter { m ->
                (q.isEmpty() ||
                    m.label().contains(q, ignoreCase = true) ||
                    m.remote.contains(q, ignoreCase = true) ||
                    provider.name.contains(q, ignoreCase = true))
            }
            if (matched.isEmpty()) null else provider to matched
        }
    }

    val entries = remember(grouped, collapsed, query.isBlank(), byId) {
        buildList {
            for ((provider, items) in grouped) {
                val isCollapsed = provider.id in collapsed && query.isBlank()
                add(PickerEntry.Header(provider, items.size, isCollapsed))
                if (!isCollapsed) {
                    items.forEach { add(PickerEntry.Item(byId.getValue(it.provider), it)) }
                }
            }
        }
    }

    val headerIndices = remember(entries) {
        entries.mapIndexedNotNull { index, entry ->
            if (entry is PickerEntry.Header) entry.provider.id to index else null
        }.toMap()
    }

    NyxBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().heightIn(max = 600.dp).padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("选择模型", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (allowClear) {
                    FilledTonalButton(
                        onClick = { onSelect(null); onDismiss() },
                        enabled = clearIssue == null,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = tokens.lavender,
                            contentColor = tokens.onLavender,
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Text(clearLabel, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (allowClear && clearIssue != null) {
                Text("无法恢复默认模型，$clearIssue", color = scheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("筛选服务商或模型…") },
                leadingIcon = { Icon(NyxIcons.Search, null, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                shape = RoundedCornerShape(50),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = tokens.glassSurfaceStrong,
                    unfocusedContainerColor = tokens.glassSurfaceStrong,
                    focusedBorderColor = tokens.lavender,
                    unfocusedBorderColor = tokens.cardBorder,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))

            if (grouped.isEmpty()) {
                Box(
                    Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (models.isEmpty()) emptyMessage ?: "请先在「设置 → 模型服务商」中添加模型" else "没有匹配的模型",
                        color = scheme.onSurfaceVariant,
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    verticalAlignment = Alignment.Top,
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(entries, key = { it.key }) { entry ->
                            when (entry) {
                                is PickerEntry.Header -> {
                                    val p = entry.provider
                                    Surface(
                                        onClick = { if (query.isBlank()) collapse(p.id, !entry.collapsed) },
                                        shape = RoundedCornerShape(16.dp),
                                        color = if (entry.collapsed) tokens.glassSurfaceStrong else Color.Transparent,
                                        border = if (entry.collapsed) BorderStroke(1.dp, glassBorderBrush(tokens)) else null,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                if (entry.collapsed) NyxIcons.ChevronCollapsed else NyxIcons.ChevronDown,
                                                contentDescription = null,
                                                tint = if (p.enabled) scheme.primary else tokens.mutedText,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            ProviderBadge(p, 22.dp)
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                p.name,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (p.enabled) scheme.onSurface else tokens.mutedText,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (!p.enabled) {
                                                CapabilityTag("已停用", scheme.secondaryContainer, tokens.mutedText)
                                                Spacer(Modifier.width(6.dp))
                                            }
                                            Text(
                                                if (entry.collapsed) "${entry.count} 个 · 已折叠" else "${entry.count} 个模型",
                                                color = scheme.onSurfaceVariant,
                                                style = MaterialTheme.typography.labelSmall,
                                            )
                                        }
                                    }
                                }

                                is PickerEntry.Item -> {
                                    val m = entry.model
                                    val p = entry.provider
                                    val isSelected = m.id == selectedId
                                    val issue = modelIssue(m, p)
                                    Surface(
                                        onClick = { onSelect(m.id); onDismiss() },
                                        enabled = issue == null,
                                        shape = RoundedCornerShape(18.dp),
                                        color = if (isSelected) tokens.glassTint else tokens.glassSurfaceStrong,
                                        border = BorderStroke(
                                            if (isSelected) 1.4.dp else 1.dp,
                                            if (isSelected) glassBorderBrush(tokens, emphasized = true) else glassBorderBrush(tokens),
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .alpha(if (p.enabled) 1f else 0.6f),
                                    ) {
                                        Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                ModelBadge(m.remote, m.alias, p)
                                                Spacer(Modifier.width(8.dp))
                                                Text(
                                                    m.label(),
                                                    style = MaterialTheme.typography.titleSmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                if (isSelected) {
                                                    CapabilityTag("✓ 当前", tokens.lavender, tokens.onLavender)
                                                }
                                            }
                                            ModelCapabilitiesRow(m)
                                            if (issue != null) Text(issue, style = MaterialTheme.typography.bodySmall, color = scheme.error)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (grouped.size > 1) {
                        val firstVisibleIdx by remember { derivedStateOf { listState.firstVisibleItemIndex } }
                        Spacer(Modifier.width(10.dp))
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = tokens.glassSurfaceStrong,
                            border = BorderStroke(1.dp, glassBorderBrush(tokens)),
                            shadowElevation = if (tokens.isDark) 0.dp else 2.dp,
                            modifier = Modifier.width(44.dp).padding(vertical = 2.dp),
                        ) {
                            Column(
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .padding(vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                grouped.forEach { (provider, _) ->
                                    val targetIdx = headerIndices[provider.id] ?: 0
                                    val isCurrent = entries.getOrNull(firstVisibleIdx)?.let {
                                        when (it) {
                                            is PickerEntry.Header -> it.provider.id == provider.id
                                            is PickerEntry.Item -> it.provider.id == provider.id || (provider.managedNyx && it.provider.managedNyx)
                                        }
                                    } == true
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(if (isCurrent) tokens.lavender else Color.Transparent)
                                            .clickable {
                                                collapse(provider.id, false)
                                                scope.launch {
                                                    val idx = headerIndices[provider.id] ?: targetIdx
                                                    listState.animateScrollToItem(idx)
                                                }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        ProviderBadge(provider, 26.dp)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
fun Sheet(
    title: String,
    close: () -> Unit,
    action: String = "保存",
    accept: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    AlertDialog(
        onDismissRequest = close,
        containerColor = LocalNyxTokens.current.glassSheetBg.copy(alpha = 1f),
        shape = RoundedCornerShape(26.dp),
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        },
        confirmButton = {
            if (accept != null) Button(onClick = accept, shape = RoundedCornerShape(50)) { Text(action) }
        },
        dismissButton = {
            TextButton(onClick = close) { Text(if (accept == null) "关闭" else "取消") }
        },
    )
}

@Composable
fun Field(title: String, text: String, multiline: Boolean = false, edit: (String) -> Unit) {
    OutlinedTextField(
        value = text,
        onValueChange = edit,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(title) },
        shape = RoundedCornerShape(16.dp),
        singleLine = !multiline,
        maxLines = if (multiline) 8 else 1,
    )
}

@Composable
fun Toggle(title: String, on: Boolean, edit: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(on, edit, modifier = Modifier.semantics { contentDescription = title }, colors = nyxSwitchColors())
    }
}

@Composable
fun Panel(block: @Composable ColumnScope.() -> Unit) {
    val tokens = LocalNyxTokens.current
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = tokens.glassSurfaceStrong,
        border = BorderStroke(1.dp, glassBorderBrush(tokens)),
        shadowElevation = if (tokens.isDark) 0.dp else 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = block)
    }
}

@Composable
fun ModelChoice(
    vm: Workspace,
    id: String?,
    fallback: String,
    allowClear: Boolean = true,
    drawing: Boolean = false,
    choose: (String?) -> Unit,
) {
    val models by vm.models.collectAsState()
    val providers by vm.providers.collectAsState()
    var show by remember { mutableStateOf(false) }
    fun label(m: Model): String = (providers.find { it.id == m.provider }?.let {
        it.name + if (it.enabled) "" else "（已停用）"
    } ?: "不可用") + " · " + m.label()

    val current = models.find { it.id == id }
    val provider = providers.find { it.id == current?.provider }
    OutlinedButton(
        onClick = { show = true },
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (current != null && provider != null) {
            ModelBadge(current.remote, current.alias, provider, 20.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            if (id == null) fallback else current?.let(::label) ?: "指定模型不可用",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Icon(NyxIcons.ChevronDown, null, modifier = Modifier.size(18.dp))
    }
    if (drawing && id != null) {
        if (provider == null || !provider.enabled || !provider.protocol.supportsImagesApi || current?.drawingCandidate() != true)
            Text("此模型当前无法用于绘图，请更换或清除选择。", color = MaterialTheme.colorScheme.error)
    }
    if (show) {
        RefreshNyxModels(vm)
        ModelPickerSheet(
            providers = providers,
            models = models,
            modelIssue = { model, source ->
                when {
                    !source.enabled -> "服务商已停用"
                    drawing && !source.protocol.supportsImagesApi -> "需要兼容 OpenAI Images 的接口"
                    drawing && !model.drawingCandidate() -> "不适用于绘图"
                    !drawing && !model.chatCandidate() -> "不适用于对话"
                    else -> null
                }
            },
            emptyMessage = if (drawing) "未找到可选模型。请启用兼容 OpenAI Images 的服务商，并将模型类型设为绘图或自动。" else null,
            selectedId = id,
            allowClear = allowClear,
            clearLabel = fallback,
            onSelect = choose,
            onDismiss = { show = false },
        )
    }
}
