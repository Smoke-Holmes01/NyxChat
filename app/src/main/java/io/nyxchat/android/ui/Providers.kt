package io.nyxchat.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val providerTemplates = listOf(
    Provider(name = "OpenAI"),
    Provider(name = "Anthropic").switchTo(Protocol.CLAUDE),
    Provider(name = "Google").switchTo(Protocol.GEMINI),
    deepSeek,
    Provider(name = "SiliconFlow", base = "https://api.siliconflow.cn/v1"),
    Provider(name = "MiniMax", base = "https://api.minimaxi.com/v1"),
    Provider(name = "智谱 GLM", base = "https://open.bigmodel.cn/api/paas/v4"),
    Provider(name = "通义千问", base = "https://dashscope.aliyuncs.com/compatible-mode/v1"),
    Provider(name = "Kimi", base = "https://api.moonshot.cn/v1"),
    Provider(name = "豆包", base = "https://ark.cn-beijing.volces.com/api/v3"),
    grok, grokWeb, azureWeb,
    Provider(name = "OpenRouter", base = "https://openrouter.ai/api/v1"),
)

private val compatible = listOf(
    "GPT 兼容" to Protocol.CHAT,
    "GPT Responses" to Protocol.RESPONSES,
    "Claude 兼容" to Protocol.CLAUDE,
    "Gemini 兼容" to Protocol.GEMINI,
    "Vertex AI" to Protocol.VERTEX,
)
private val nyxCard = Provider(id = NYX_PREFIX, name = "NyxAI", base = NYX_BASE)

@Composable
private fun ProviderRow(p: Provider, count: Int, toggle: ((Boolean) -> Unit)?, open: () -> Unit) {
    val tokens = LocalNyxTokens.current
    Surface(onClick = open, shape = RoundedCornerShape(20.dp), color = tokens.glassSurfaceStrong,
        border = BorderStroke(1.dp, glassBorderBrush(tokens)), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            ProviderBadge(p)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val service = if (p.managedNyx) "内置" else p.protocol.label
                Text("$service · $count 个模型", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (toggle == null) Icon(NyxIcons.ChevronRight, null, tint = tokens.mutedText)
            else Switch(p.enabled, toggle, modifier = Modifier.testTag("provider-enabled-${p.id}"), colors = nyxSwitchColors())
        }
    }
}

@Composable
private fun NyxProviderSettings(vm: Workspace, models: List<Model>, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var editModelId by remember { mutableStateOf<String?>(null) }
    val options by vm.options.collectAsState()
    val providers by vm.providers.collectAsState()
    val tokens = LocalNyxTokens.current
    Sheet("NyxAI", close) {
        ProviderIconEditor(vm, nyxCard)
        if (vm.app.nyxAi.account == null) {
            Text("请从侧栏头像进入个人资料，连接 NyxAI。")
        } else {
            Button({
                refreshing = true
                scope.launch {
                    try { result = "已同步 ${vm.app.nyxAi.refresh()} 个模型" }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { result = e.explain() }
                    finally { refreshing = false }
                }
            }, enabled = !refreshing) { Text(if (refreshing) "同步中…" else "刷新模型") }
            if (result.isNotBlank()) Text(result)
            if (models.isEmpty()) Text("暂无可用模型")
            else Text(
                "点击任意模型可手动修改图片输入、推理、工具与上下文等能力。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val groups = listOf(
                "默认聊天模型" to models.filter { it.chatCandidate() },
                "默认生图模型" to models.filter { it.drawingCandidate() },
                "其他模型" to models.filter { !it.chatCandidate() && !it.drawingCandidate() },
            )
            for ((title, items) in groups) {
                if (items.isEmpty()) continue
                SectionTitle(title)
                for (model in items) {
                    val drawing = model.drawingCandidate()
                    Surface(
                        onClick = { editModelId = model.id },
                        shape = RoundedCornerShape(16.dp),
                        color = tokens.glassSurfaceStrong,
                        border = BorderStroke(1.dp, tokens.cardBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ModelBadge(model.remote, model.alias, nyxCard)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(model.label(), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                ModelCapabilitiesRow(model)
                            }
                            if (drawing || model.chatCandidate()) {
                                val selected = if (drawing) options.imageModel else options.global
                                RadioButton(
                                    selected == model.id,
                                    {
                                        vm.app.edit { if (drawing) it.copy(imageModel = model.id) else it.copy(global = model.id) }
                                    },
                                    enabled = providers.any { it.id == model.provider && it.enabled },
                                    modifier = Modifier.testTag("nyx-default-${model.id}"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    val editingTarget = editModelId?.let { targetId -> models.find { it.id == targetId } }
    if (editingTarget != null) {
        ModelEditor(vm, editingTarget, models) { editModelId = null }
    }
}

@Composable
fun ProvidersListScreen(vm: Workspace) {
    val providers by vm.providers.collectAsState()
    val models by vm.models.collectAsState()
    val scope = rememberCoroutineScope()
    var search by remember { mutableStateOf("") }
    var add by remember { mutableStateOf(false) }
    var manageNyx by remember { mutableStateOf(false) }
    val term = search.trim()
    val nyx = providers.filter { it.managedNyx }
    val managed = models.filter { it.provider.startsWith(NYX_PREFIX) }
    val groups = remember(models) { models.groupBy { it.provider } }
    fun matches(p: Provider, list: List<Model>) =
        p.name.contains(term, true) || p.protocol.label.contains(term, true) || p.base.contains(term, true) ||
            list.any { it.remote.contains(term, true) || it.label().contains(term, true) }
    val showNyx = matches(nyxCard, managed)
    val filtered = providers.filter { !it.managedNyx && matches(it, groups[it.id].orEmpty()) }
    val templates = providerTemplates.filter { matches(it, emptyList()) }
    fun create(template: Provider) {
        add = false
        vm.openProvider(null, template.copy(id = uid()))
    }

    Column(Modifier.fillMaxSize()) {
        TopBackBar("模型服务商", onBack = vm::navigateBack, trailing = {
            ImportProvider(vm)
            FilledTonalButton({ add = true }, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("+ 添加") }
        })
        OutlinedTextField(search, { search = it }, singleLine = true, shape = RoundedCornerShape(50),
            modifier = Modifier.fillMaxWidth().padding(16.dp, 6.dp).testTag("provider-search"),
            placeholder = { Text("搜索服务商或模型") },
            leadingIcon = { Icon(NyxIcons.Search, null, modifier = Modifier.size(18.dp)) },
            trailingIcon = if (search.isEmpty()) null else {
                { IconButton({ search = "" }) { Icon(NyxIcons.Close, "清除搜索") } }
            })
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (showNyx) item {
                ProviderRow(nyxCard.copy(enabled = nyx.any { it.enabled }), managed.size,
                    if (nyx.isEmpty()) null else { value ->
                        scope.launch {
                            try { vm.app.nyxAi.setEnabled(value) }
                            catch (e: Exception) { vm.app.report(e.explain()) }
                        }
                    }) { manageNyx = true }
            }
            items(filtered, key = { it.id }) { p ->
                ProviderRow(p, groups[p.id].orEmpty().size, { vm.engine.setProviderEnabled(p, it) }) {
                    vm.openProvider(p.id)
                }
            }
            if (templates.isNotEmpty()) {
                item { SectionTitle("服务商模板", Modifier.padding(top = 10.dp)) }
                items(templates.chunked(2)) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { preset ->
                            Surface(onClick = { create(preset) }, modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(16.dp), color = LocalNyxTokens.current.glassSurfaceStrong) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    ProviderBadge(preset, 32.dp, useCustom = false)
                                    Spacer(Modifier.width(8.dp))
                                    Text(preset.name, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            } else if (!showNyx && filtered.isEmpty()) item { Text("没有匹配的服务商") }
        }
    }
    if (manageNyx) NyxProviderSettings(vm, managed) { manageNyx = false }
    if (add) Sheet("添加服务商", { add = false }) {
        compatible.forEach { (label, protocol) ->
            val template = remember(protocol) { Provider(name = label).switchTo(protocol) }
            Row(Modifier.fillMaxWidth().clickable { create(template) }.padding(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ProviderBadge(template, 32.dp, useCustom = false)
                Spacer(Modifier.width(12.dp))
                Text(label, Modifier.weight(1f))
                Icon(NyxIcons.ChevronRight, null)
            }
        }
        HorizontalDivider()
        ChatGptConnect(vm)
    }
}

@Composable
fun ProviderDetailScreen(vm: Workspace) {
    val providers by vm.providers.collectAsState()
    val models by vm.models.collectAsState()
    val options by vm.options.collectAsState()
    val existing = providers.find { it.id == vm.editingProviderId }
    val baseProvider = remember(vm.editingProviderId, existing) { existing ?: vm.providerDraft ?: Provider() }

    var p by remember(baseProvider.id, existing) { mutableStateOf(baseProvider) }
    var key by remember(baseProvider.id) { mutableStateOf("") }
    var vertex by remember(baseProvider.id, existing, p.protocol) { mutableStateOf(VertexForm.from(p)) }
    val vertexDirty = p.protocol == Protocol.VERTEX && vertex != VertexForm.from(p)
    var showKey by remember { mutableStateOf(false) }
    var clearKey by remember(baseProvider.id) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var activeTab by remember(baseProvider.id) { mutableIntStateOf(0) }

    var editModel by remember { mutableStateOf<Model?>(null) }
    var browseRemote by remember { mutableStateOf(false) }
    var testTarget by remember { mutableStateOf<Target?>(null) }
    var deleteConfirm by remember { mutableStateOf(false) }
    var share by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val tokens = LocalNyxTokens.current
    val providerModels = remember(models, p.id) { models.filter { it.provider == p.id } }

    fun saveProvider(onSaved: (Provider) -> Unit = {}) {
        if (busy) return
        val fields = p
        val form = vertex
        val clear = clearKey
        val typed = key.trim()
        scope.launch {
            busy = true
            try {
                val draft = if (fields.protocol == Protocol.VERTEX) form.configure(fields, clear) else fields
                if (draft.name.isBlank()) throw Problem("请填写服务商名称")
                draft.validateProtocol()
                draft.checkHeadersFor(existing)
                draft.checkBalance()
                endpoint(draft, draft.chatPath)
                endpoint(draft, draft.modelsPath)
                draft.checkKeyReuse(existing, typed.isNotBlank(), clear)
                val saved = withContext(Dispatchers.IO) {
                    val encrypted = when {
                        draft.protocol == Protocol.VERTEX -> draft.encryptedKey
                        clear -> ""
                        typed.isNotBlank() -> Vault.seal(typed, draft.id)
                        else -> existing?.encryptedKey.orEmpty()
                    }
                    val next = draft.copy(encryptedKey = encrypted)
                    vm.app.db.runInTransaction {
                        if (vm.dao.provider(next.id) != existing) throw Problem("配置已变更，请重新打开服务商")
                        vm.dao.put(next)
                    }
                    next
                }
                vm.editingProviderId = saved.id
                vertex = VertexForm.from(saved)
                key = ""
                clearKey = false
                vm.app.report("服务商配置已保存")
                onSaved(saved)
            } catch (e: Exception) {
                vm.app.report(e.explain())
            } finally {
                busy = false
            }
        }
    }

    if (share && existing != null) ExportProvider(vm, existing, providerModels) { share = false }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            TopBackBar(
                title = p.name.ifBlank { "添加服务商" },
                onBack = { vm.navigateBack() },
                leading = { ProviderBadge(p, 30.dp) },
                trailing = {
                    IconButton(enabled = existing != null && p.protocol != Protocol.CHATGPT, onClick = { share = true }) {
                        Icon(NyxIcons.Share, contentDescription = "分享配置", modifier = Modifier.size(20.dp))
                    }
                },
            )

            // 3-Tab Pill Switcher (基础配置 / 模型列表 / 高级设置)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val tabs = listOf(
                    Triple(0, "基础配置", NyxIcons.Wrench),
                    Triple(1, "模型列表", NyxIcons.Compress),
                    Triple(2, "高级设置", NyxIcons.SettingsGear),
                )
                tabs.forEach { (idx, label, icon) ->
                    val selected = activeTab == idx
                    Surface(
                        onClick = {
                            if (idx != 0 && existing == null) {
                                vm.app.report("请先保存服务商基础配置")
                            } else if (idx == 1 && (p != existing || vertexDirty || key.isNotEmpty() || clearKey)) {
                                vm.app.report("请先保存服务商配置，再管理模型")
                            } else {
                                activeTab = idx
                            }
                        },
                        shape = RoundedCornerShape(50),
                        color = if (selected) tokens.lavender else tokens.glassSurfaceStrong,
                        border = if (selected) null else BorderStroke(1.dp, glassBorderBrush(tokens)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (selected) {
                                Icon(icon, null, tint = tokens.onLavender, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(
                                label,
                                color = if (selected) tokens.onLavender else scheme.onSurface,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }

            when (activeTab) {
                // Screen 08: Provider Detail - Configuration
                0 -> {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(bottom = 80.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (existing != null) ProviderIconEditor(vm, existing)
                        if (existing?.protocol == Protocol.CHATGPT) {
                            ChatGptAccountPanel(vm, existing) { browseRemote = true }
                        } else {
                            Panel {
                                if (p.protocol == Protocol.RESPONSES && p.name == azureWeb.name)
                                    Text("地址填 https://资源名.openai.azure.com/openai/v1，模型 ID 填部署名称。在聊天中开启「模型搜索」后会使用微软的联网工具。",
                                        style = MaterialTheme.typography.bodySmall)
                                if (p.protocol == Protocol.RESPONSES && p.base == grok.base)
                                    Text("选择支持联网的 Grok 模型，在聊天中开启「模型搜索」。搜索可能另行计费。",
                                        style = MaterialTheme.typography.bodySmall)
                                Toggle("启用服务商", p.enabled) { p = p.copy(enabled = it) }
                                var expanded by remember { mutableStateOf(false) }
                                Box {
                                    OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                                        Text("接口协议 · ${p.protocol.label}  ▾")
                                    }
                                    DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                                        Protocol.entries.filterNot { it == Protocol.CHATGPT }.forEach { type ->
                                            DropdownMenuItem(text = { Text(type.label) }, onClick = {
                                                val next = p.switchTo(type)
                                                if (type != p.protocol) clearKey = false
                                                if (p.base != next.base) {
                                                    key = ""
                                                    showKey = false
                                                }
                                                p = if (type == Protocol.VERTEX && next.name.isBlank()) next.copy(name = type.label) else next
                                                expanded = false
                                            })
                                        }
                                    }
                                }
                                if (p.protocol == Protocol.CLAUDE) {
                                    Text("提示缓存时长", style = MaterialTheme.typography.labelMedium)
                                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        for ((ttl, label) in listOf(null to "关闭", "5m" to "5 分钟", "1h" to "1 小时")) {
                                            FilterChip(p.cacheTtl == ttl, { p = p.copy(cacheTtl = ttl) }, { Text(label) })
                                        }
                                    }
                                    Text("开启后服务商可缓存对话前缀，可能产生额外费用。", style = MaterialTheme.typography.bodySmall)
                                }
                            }

                            Panel {
                                Text("名称", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                                OutlinedTextField(
                                    value = p.name,
                                    onValueChange = { p = p.copy(name = it) },
                                    placeholder = { Text("例如 OpenAI / DeepSeek") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            if (p.protocol == Protocol.VERTEX) {
                                VertexSettings(vm.app, p, vertex, clearKey) { form, clear ->
                                    vertex = form
                                    clearKey = clear
                                    if (clear) p = p.copy(enabled = false)
                                }
                            } else {
                                Panel {
                                    Text("API 密钥", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                                    OutlinedTextField(
                                        value = key,
                                        onValueChange = { key = it },
                                        enabled = !clearKey,
                                        singleLine = true,
                                        placeholder = {
                                            Text(if (p.encryptedKey.isEmpty()) "输入 API 密钥" else "留空保留现有密钥")
                                        },
                                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                                        trailingIcon = {
                                            IconButton(onClick = { showKey = !showKey }) {
                                                Icon(if (showKey) NyxIcons.EyeOff else NyxIcons.Eye, contentDescription = "切换显隐", modifier = Modifier.size(18.dp))
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    if (p.encryptedKey.isNotEmpty()) {
                                        Toggle("清除现有密钥", clearKey) { clearKey = it }
                                    }
                                }

                                Panel {
                                    if (p.sealedHeaders != null && existing != null) {
                                        Text("更换地址前需清除与原地址绑定的请求头。", style = MaterialTheme.typography.bodySmall)
                                        TextButton({ p = p.copy(sealedHeaders = null) }) { Text("同时清除原请求头") }
                                    }
                                    Text("API 基础地址（含版本前缀）", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                                    OutlinedTextField(
                                        value = p.base,
                                        onValueChange = {
                                            if (p.base != it.trim() && existing != null) {
                                                key = ""
                                                showKey = false
                                            }
                                            p = p.copy(base = it.trim())
                                        },
                                        singleLine = true,
                                        trailingIcon = {
                                            IconButton(onClick = { key = ""; showKey = false; p = p.copy(base = p.protocol.base) }) {
                                                Icon(NyxIcons.Reset, contentDescription = "恢复默认地址", modifier = Modifier.size(18.dp))
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }

                                Panel {
                                    Text("接口路径", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                                    Field(if (p.protocol == Protocol.GEMINI) "模型路径（自动追加 ID 和方法）" else "聊天路径", p.chatPath) { p = p.copy(chatPath = it.trim()) }
                                    Field("模型列表路径", p.modelsPath) { p = p.copy(modelsPath = it.trim()) }
                                }
                            }
                        }
                    }
                }

                // Screen 09: Provider Detail - Models List
                1 -> {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (providerModels.isEmpty()) {
                            item {
                                Panel {
                                    Text("暂无已添加模型", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "点击底部左侧图标从服务商拉取模型列表，或点「+ 添加新模型」手动填写模型 ID。",
                                        color = scheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        } else {
                            items(providerModels, key = { it.id }) { m ->
                                val isGlobal = options.global == m.id
                                var menuOpen by remember { mutableStateOf(false) }
                                Surface(
                                    onClick = { editModel = m },
                                    shape = RoundedCornerShape(22.dp),
                                    color = if (isGlobal) tokens.glassTint else tokens.glassSurfaceStrong,
                                    border = BorderStroke(
                                        if (isGlobal) 1.3.dp else 1.dp,
                                        if (isGlobal) glassBorderBrush(tokens, emphasized = true) else glassBorderBrush(tokens),
                                    ),
                                    shadowElevation = if (tokens.isDark) 0.dp else 2.dp,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        ModelBadge(m.remote, m.alias, p, 40.dp)
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(
                                                    m.label(),
                                                    style = MaterialTheme.typography.titleSmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                if (isGlobal) {
                                                    CapabilityTag("✓ 全局默认", scheme.primaryContainer, scheme.primary)
                                                }
                                            }
                                            ModelCapabilitiesRow(m)
                                        }
                                        Box {
                                            IconButton(onClick = { menuOpen = true }) {
                                                Icon(NyxIcons.MoreVert, contentDescription = "模型操作", tint = scheme.onSurfaceVariant)
                                            }
                                            DropdownMenu(
                                                expanded = menuOpen,
                                                onDismissRequest = { menuOpen = false },
                                                containerColor = scheme.surfaceContainerHigh,
                                                shape = RoundedCornerShape(14.dp),
                                            ) {
                                                DropdownMenuItem(
                                                    text = { Text("配置模型") },
                                                    onClick = { menuOpen = false; editModel = m },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text("对话测试") },
                                                    enabled = p.enabled && m.chatCandidate(),
                                                    onClick = { menuOpen = false; testTarget = Target(m, existing ?: p) },
                                                )
                                                DropdownMenuItem(
                                                    enabled = m.chatCandidate(),
                                                    text = { Text(if (isGlobal) "✓ 已为全局默认" else "设为全局默认") },
                                                    onClick = {
                                                        menuOpen = false
                                                        vm.app.edit { it.copy(global = m.id) }
                                                    },
                                                )
                                                HorizontalDivider(color = tokens.cardBorder)
                                                DropdownMenuItem(
                                                    text = { Text("删除模型", color = scheme.error) },
                                                    onClick = {
                                                        menuOpen = false
                                                        if (options.global == m.id) vm.app.edit { it.copy(global = null) }
                                                        vm.engine.deleteModel(m.id)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Advanced Settings Tab
                else -> {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (existing != null) {
                            if (p != existing || vertexDirty || key.isNotBlank() || clearKey) {
                                Text("高级设置使用已保存的服务地址。请先保存基础设置，或放弃未保存的修改。")
                                TextButton({ p = existing; vertex = VertexForm.from(existing); key = ""; clearKey = false }) { Text("放弃基础设置修改") }
                            } else if (existing.protocol == Protocol.CHATGPT) {
                                Panel {
                                    Text("ChatGPT 固定使用 OpenAI 的模型目录与 Responses 接口，按套餐授权。")
                                    Text("仅支持流式接口。关闭流式显示时，会等待完整回复后展示。")
                                    ManagePlan(vm)
                                }
                            } else if (existing.protocol == Protocol.VERTEX) {
                                Panel {
                                    Text("Vertex AI 使用固定的 Google 接口和服务账号认证。")
                                    Text(existing.base, style = MaterialTheme.typography.bodySmall)
                                    Text("如需更换账号，请在基础配置中重新导入文件。")
                                }
                            } else ProviderAdvanced(vm, existing)
                        }
                    }
                }
            }
        }

        // Floating Bottom Pill Dock (on Tab 0 & Tab 1)
        if (activeTab == 0 || activeTab == 1) {
            Surface(
                shape = RoundedCornerShape(50),
                color = tokens.dockBg,
                border = BorderStroke(1.dp, glassBorderBrush(tokens, emphasized = true)),
                shadowElevation = if (tokens.isDark) 4.dp else 6.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (activeTab == 0 && existing?.protocol == Protocol.CHATGPT) {
                        TextButton(onClick = { deleteConfirm = true }) {
                            Text("删除账号配置", color = scheme.error)
                        }
                        Button(onClick = { activeTab = 1 }) { Text("模型列表") }
                    } else if (activeTab == 0) {
                        IconButton(
                            enabled = !busy,
                            onClick = {
                                scope.launch {
                                    try {
                                        val testProvider = if (p.protocol == Protocol.VERTEX)
                                            vertex.configure(p, clearKey) else p
                                        testProvider.checkHeadersFor(existing)
                                        testProvider.checkKeyReuse(existing, key.isNotBlank(), clearKey)
                                        val rawKey = when {
                                            testProvider.protocol == Protocol.VERTEX -> ""
                                            clearKey -> ""
                                            key.isNotBlank() -> key.trim()
                                            existing != null -> withContext(Dispatchers.IO) { Vault.open(existing) }
                                            else -> ""
                                        }
                                        val found = withContext(Dispatchers.IO) { vm.app.api.models(testProvider, rawKey) }
                                        vm.app.report(if (testProvider.protocol == Protocol.VERTEX) "已读取 ${found.size} 个目录模型，请另行测试模型权限"
                                            else "连接成功，发现 ${found.size} 个模型")
                                    } catch (e: Exception) {
                                        vm.app.report(e.explain())
                                    }
                                }
                            },
                        ) {
                            Icon(NyxIcons.Plug, contentDescription = "连接测试", tint = scheme.onSurface, modifier = Modifier.size(20.dp))
                        }
                        if (existing != null) {
                            IconButton(enabled = !busy, onClick = { deleteConfirm = true }) {
                                Icon(NyxIcons.Delete, contentDescription = "删除服务商", tint = scheme.error, modifier = Modifier.size(20.dp))
                            }
                        }
                        Button(
                            enabled = !busy,
                            onClick = { saveProvider() },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = tokens.lavender, contentColor = tokens.onLavender),
                            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 8.dp),
                            modifier = Modifier.height(40.dp),
                        ) {
                            Icon(NyxIcons.Save, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("保存", fontWeight = FontWeight.Bold)
                        }
                    } else {
                        IconButton(onClick = { browseRemote = true }) {
                            Icon(NyxIcons.Compress, contentDescription = "连接与列表", tint = scheme.onSurface, modifier = Modifier.size(20.dp))
                        }
                        Button(
                            onClick = { editModel = Model(provider = p.id) },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = tokens.lavender, contentColor = tokens.onLavender),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                            modifier = Modifier.height(40.dp),
                        ) {
                            Icon(NyxIcons.Plus, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("添加新模型", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }

    if (deleteConfirm && existing != null) {
        Sheet(
            title = "删除服务商「${existing.name}」？",
            close = { deleteConfirm = false },
            action = "删除",
            accept = {
                if (options.global != null && providerModels.any { it.id == options.global }) {
                    vm.app.edit { it.copy(global = null) }
                }
                if (existing.protocol == Protocol.CHATGPT) vm.app.disconnectChatGpt(existing.id, delete = true)
                else vm.engine.deleteProvider(existing.id)
                vm.app.resetProviderIcon(existing)
                deleteConfirm = false
                vm.navigateBack()
            },
        ) {
            if (existing.protocol == Protocol.CHATGPT) Text("同时退出账号并清除本机授权。")
            Text("该服务商下的 ${providerModels.size} 个模型也将一并删除，无法恢复。")
        }
    }

    if (browseRemote && existing != null) {
        RemoteModelsSheet(
            vm = vm,
            provider = existing,
            models = models,
            onPick = { picked ->
                editModel = picked
                browseRemote = false
            },
            onDismiss = { browseRemote = false },
        )
    }

    editModel?.let { model ->
        ModelEditor(vm, model, models) { editModel = null }
    }

    testTarget?.let { target ->
        val testScope = rememberCoroutineScope()
        var status by remember { mutableStateOf("将发送一条独立的简短测试消息，可能产生费用。") }
        var testing by remember { mutableStateOf(false) }
        var mode by remember { mutableStateOf(TestMode.STREAM) }
        Sheet(
            title = "对话测试",
            close = { testTarget = null },
            action = "开始测试",
            accept = {
                if (!testing) testScope.launch {
                    testing = true
                    status = "正在请求…"
                    try {
                        val result = vm.app.api.diagnose(target, mode) { status = it }
                        status = "测试成功 · " + result
                    } catch (e: Exception) {
                        status = e.explain()
                    } finally {
                        testing = false
                    }
                }
            },
        ) {
            Text(target.label, fontWeight = FontWeight.SemiBold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (type in TestMode.entries) {
                    if (target.provider.protocol == Protocol.CHATGPT && type == TestMode.SINGLE) continue
                    FilterChip(mode == type, { mode = type; status = "将发送一次独立请求，可能产生费用。" },
                        { Text(type.label) }, enabled = !testing)
                }
            }
            if (mode == TestMode.TOOL) Text("只验证模型能否发出调用，不实际读取设备信息。")
            Text(status)
        }
    }
}

@Composable
private fun RemoteModelsSheet(
    vm: Workspace,
    provider: Provider,
    models: List<Model>,
    onPick: (Model) -> Unit,
    onDismiss: () -> Unit,
) {
    var status by remember { mutableStateOf("正在获取模型…") }
    var list by remember { mutableStateOf(emptyList<Remote>()) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(provider) {
        try {
            val found = withContext(Dispatchers.IO) { vm.app.api.models(provider, Vault.open(provider)) }
            list = found
            val byName = found.associateBy { it.name }
            vm.engine.run {
                vm.dao.forProvider(provider.id).forEach { m -> byName[m.remote]?.let { vm.dao.put(it.update(m)) } }
            }
            status = "连接成功，共 ${found.size} 个模型"
        } catch (e: Exception) {
            status = e.explain()
        }
    }

    var batch by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Sheet("连接与列表", onDismiss) {
        Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        if (provider.protocol == Protocol.CHATGPT) ManagePlan(vm)
        Field("筛选模型 ID", query) { query = it }
        val filtered = list.filter { it.name.contains(query, true) || it.displayName?.contains(query, true) == true }
        Toggle("批量添加", batch) { batch = it }
        if (batch) {
            val available = filtered.filter { r -> models.none { it.provider == provider.id && it.remote == r.name } }
            TextButton({ selected = if (selected.isNotEmpty()) emptySet() else available.map { it.name }.toSet() }) {
                Text(if (selected.isEmpty()) "全选筛选结果（${available.size}）" else "清空已选")
            }
            Button(enabled = selected.isNotEmpty() && !saving, onClick = {
                saving = true
                val targets = list.filter { it.name in selected }
                scope.launch {
                    try {
                        val inserted = withContext(Dispatchers.IO) {
                            vm.app.db.runInTransaction(java.util.concurrent.Callable {
                                val existing = vm.dao.forProvider(provider.id).map { it.remote }.toSet()
                                targets.filterNot { it.name in existing }.map { remote ->
                                    remote.update(Model(provider = provider.id, remote = remote.name)).also { vm.dao.put(it) }
                                }
                            })
                        }
                        inserted.firstOrNull { it.chatCandidate() }?.let { m -> vm.app.edit { it.copy(global = it.global ?: m.id) } }
                        vm.app.report("已添加 ${inserted.size} 个模型")
                        onDismiss()
                    } catch (e: Exception) { vm.app.report(e.explain()) }
                    finally { saving = false }
                }
            }) { Text("添加已选 ${selected.size} 个模型") }
        }
        for (item in filtered.take(60)) {
            if (batch) {
                val added = models.any { it.provider == provider.id && it.remote == item.name }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(added || item.name in selected, { v ->
                        selected = if (v) selected + item.name else selected - item.name
                    }, enabled = !added && !saving)
                    ModelBadge(item.name, item.displayName.orEmpty(), provider)
                    Spacer(Modifier.width(8.dp))
                    Text(item.displayName ?: item.name)
                }
                continue
            }
            TextButton(
                onClick = {
                    val old = models.find { it.provider == provider.id && it.remote == item.name }
                    onPick(item.update(old ?: Model(provider = provider.id, remote = item.name)))
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                ModelBadge(item.name, item.displayName.orEmpty(), provider)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(item.displayName ?: item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ModelCapabilitiesRow(remember(item, provider.id) { item.update(Model(provider = provider.id, remote = item.name)) })
                }
            }
        }
        if (filtered.size > 60) Text("显示前 60 项，请输入关键词筛选", style = MaterialTheme.typography.bodySmall)
    }
}

private fun Boolean?.description() = when (this) {
    true -> "支持"
    false -> "不支持"
    null -> "待确认"
}

@Composable
private fun Capability(label: String, auto: Boolean?, override: Boolean?, set: (Boolean?) -> Unit) {
    Text(label + " · 自动识别" + auto.description(), style = MaterialTheme.typography.labelLarge)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(null, true, false).forEach { v ->
            FilterChip(
                selected = override == v,
                onClick = { set(v) },
                label = { Text(if (v == null) "自动" else v.description()) },
            )
        }
    }
}

@Composable
private fun ModelEditor(vm: Workspace, initial: Model, models: List<Model>, close: () -> Unit) {
    val catalogRev by ModelRegistry.revision.collectAsState()
    var model by remember { mutableStateOf(initial) }
    var window by remember { mutableStateOf(model.window.takeIf { it > 0 }?.toString().orEmpty()) }
    val parsedWindow = if (window.isBlank()) 0 else window.positiveWindow()
    val windowError = "上下文窗口请留空或填写 1 到 2147483647 的整数"
    val existing = models.any { it.id == model.id }
    val isManagedNyx = model.provider.startsWith(NYX_PREFIX)
    val inferredKindLabel = remember(model, catalogRev) { (model.inferredKind() ?: ModelKind.CHAT).label }
    val autoWin = remember(model, catalogRev) { model.autoWindowValue() }
    val scope = rememberCoroutineScope()
    Sheet(
        title = "配置模型",
        close = close,
        accept = {
            if (parsedWindow == null && !model.isDrawing()) {
                vm.app.report(windowError)
                return@Sheet
            }
            val value = model.copy(window = parsedWindow ?: initial.window.coerceAtLeast(0))
            when {
                value.isDrawing() && vm.options.value.global == value.id -> vm.app.report("请先切换全局默认聊天模型")
                value.remote.isBlank() -> vm.app.report("请填写模型 ID")
                models.any { it.id != model.id && it.provider == model.provider && it.remote == model.remote } ->
                    vm.app.report("同一服务商已添加该模型")
                else -> scope.launch {
                    try {
                        withContext(Dispatchers.IO) { vm.dao.put(value) }
                        if (vm.options.value.global == null && value.chatCandidate()) vm.app.edit { it.copy(global = model.id) }
                        close()
                    } catch (e: Exception) {
                        vm.app.report(e.explain())
                    }
                }
            }
        },
    ) {
        if (isManagedNyx) {
            Text(model.label(), fontWeight = FontWeight.Bold)
            if (model.alias.isNotBlank() && model.alias != model.remote) {
                Text(model.remote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            if (!existing) Field("模型 ID", model.remote) { model = model.copy(remote = it.trim()) }
            else Text(model.remote, fontWeight = FontWeight.Bold)
            Field("显示名称（可选）", model.alias) { model = model.copy(alias = it) }
        }
        Text("模型类型")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (kind in listOf(null) + ModelKind.entries)
                FilterChip(model.kind == kind, { model = model.copy(kind = kind) },
                    { Text(kind?.label ?: "自动 · $inferredKindLabel") })
        }
        if (model.isDrawing()) {
            Text("绘图模型可在默认生图模型或助手绘图设置中选择。")
            return@Sheet
        }
        Text("聊天输出格式")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (format in listOf(null) + ReplyFormat.entries)
                FilterChip(model.output == format, { model = model.copy(output = format) },
                    { Text(format?.label ?: "默认") })
        }
        if (model.output == ReplyFormat.JSON) {
            Text("支持的协议会附加 JSON 模式。Claude 通过提示词约束。若返回内容不是对象，会保留原文并标记失败。", style = MaterialTheme.typography.bodySmall)
        }
        Field("上下文窗口，留空为未知", window) { window = it }
        if (parsedWindow == null) Text(windowError, color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall)
        else if (window.isBlank() && autoWin != null) {
            Text(
                "自动识别上下文窗口：${formatContextWindow(autoWin.toLong())}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Capability("图片输入", remember(model, catalogRev) { model.autoVisionValue() }, model.vision) {
            model = model.copy(vision = it)
        }
        Capability(
            "推理",
            remember(model, catalogRev) { model.autoReasoningValue() },
            model.reasoning,
        ) {
            model = model.copy(reasoning = it)
        }
        Capability("音频输入", remember(model, catalogRev) { model.autoAudioValue() }, model.audio) { model = model.copy(audio = it) }
        Capability("视频输入", remember(model, catalogRev) { model.autoVideoValue() }, model.video) { model = model.copy(video = it) }
        Text("Gemini 支持音视频，Chat Completions 仅支持 MP3 和 WAV。请按具体模型能力设置。", style = MaterialTheme.typography.bodySmall)
        Capability("调用工具", remember(model, catalogRev) { model.autoToolsValue() }, model.tools) {
            model = model.copy(tools = it)
        }
    }
}
