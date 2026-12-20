package io.nyxchat.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

import android.content.Intent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.core.net.toUri

@Composable
fun WebModeSheet(vm: Workspace, chat: Chat, options: Options, close: () -> Unit) {
    val config = remember(options.web) { options.webConfig() }
    val models by vm.models.collectAsState()
    val providers by vm.providers.collectAsState()
    val owners by vm.assistants.collectAsState()
    val id = chat.model ?: owners.find { it.id == chat.assistant }?.model ?: options.global
    val model = models.find { it.id == id }
    val protocol = providers.find { it.id == model?.provider }?.protocol
    var selected by remember(chat.id) { mutableStateOf(chat.webMode) }
    Sheet("联网搜索", close, "应用", {
        if (selected?.native == true && protocol == Protocol.CHAT) {
            vm.app.report("请先切换模型或使用外部搜索")
            return@Sheet
        }
        vm.engine.configure(chat) { it.copy(webMode = selected) }
        close()
    }) {
        for (mode in listOf(null) + WebMode.entries) {
            val label = when (mode) {
                null -> "关闭联网"
                WebMode.SEARCH -> "外部搜索 · ${config.search.service.title}"
                WebMode.READ -> "读取网页 · ${config.reader.service.title}"
                else -> mode.title
            }
            Row(Modifier.fillMaxWidth().clickable { selected = mode }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected == mode, { selected = mode })
                Text(label)
            }
        }
        Text(when (selected) {
            null -> "只发给当前模型。"
            WebMode.SEARCH -> {
                val max = if (config.search.service == WebService.DOUBAO) 100 else 2000
                "本轮完整提问文字会发给搜索服务，最多 $max 字。取前 ${config.count} 条结果交给模型。"
            }
            WebMode.READ -> "将本轮第一个网址交给网页服务，取最多 24000 字正文给模型。请勿使用含隐私或访问凭据的网址。"
            else -> if (protocol == Protocol.CHAT) "Chat Completions 未接入模型联网。请切换模型，或选择外部搜索或读取网页。"
                else "需要支持联网的模型。模型决定实际访问的网页，可能产生额外费用。"
        }, style = MaterialTheme.typography.bodySmall)
        Text("设置对本会话后续消息、重试和追问队列生效。", style = MaterialTheme.typography.bodySmall)
        TextButton({ close(); vm.openWeb() }) { Text("配置搜索和网页服务") }
    }
}

@Composable
fun SourceList(refs: List<Reference>, number: Int? = null) {
    val context = LocalContext.current
    if (number != null) Text("按本条回答保存的来源顺序查找，请对照原文核实。", style = MaterialTheme.typography.bodySmall)
    for ((i, item) in refs.withIndex()) {
        if (number != null && i + 1 != number) continue
        val address = link(item.url) ?: continue
        var expanded by remember(item, number) { mutableStateOf(number != null) }
        var clipped by remember(item) { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("[${i+1}] ${item.title}", style = MaterialTheme.typography.titleSmall)
            Text(address.host, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
            if (item.text.isNotBlank()) {
                Text(item.text, style = MaterialTheme.typography.bodySmall, maxLines = if (expanded) Int.MAX_VALUE else 5,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow })
            }
            if (expanded) androidx.compose.foundation.text.selection.SelectionContainer {
                Text(address.toString(), style = MaterialTheme.typography.bodySmall)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton({
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, address.toString().toUri())
                            .addCategory(Intent.CATEGORY_BROWSABLE))
                    } catch (_: RuntimeException) { (context.applicationContext as NyxApp).report("无法打开网页") }
                }) { Text("打开原文 ↗") }
                TextButton({
                    if (copyText(context, address.toString())) (context.applicationContext as NyxApp).report("已复制链接")
                }) { Text("复制链接") }
                TextButton({ expanded = !expanded }) { Text(if (expanded) "收起" else if (clipped) "展开摘要和网址" else "查看网址") }
            }
        }
        HorizontalDivider()
    }
}

@Composable
fun MessageSources(refs: List<Reference>) {
    if (refs.isEmpty()) return
    var showing by remember { mutableStateOf(false) }
    TextButton({ showing = true }) { Text("查看来源 · ${refs.size}") }
    if (showing) Sheet("网页来源", { showing = false }) { SourceList(refs) }
}

private class WebDraft(val saved: WebAccess) {
    var access by mutableStateOf(saved)
    var key by mutableStateOf("")
    var clear by mutableStateOf(false)
    var input by mutableStateOf("")
    fun resolve() = access.editKey(saved, key, clear)
}

@Composable
fun WebSettings(vm: Workspace) {
    val options by vm.options.collectAsState()
    val saved = remember(options.web) { options.webConfig() }
    val search = remember(saved) { WebDraft(saved.search) }
    val read = remember(saved) { WebDraft(saved.reader) }
    var reader by remember { mutableStateOf(false) }
    var count by remember(saved) { mutableIntStateOf(saved.count) }
    var busy by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Reference>>(emptyList()) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val draft = if (reader) read else search
    val current = draft.access
    val service = current.service
    var menu by remember { mutableStateOf(false) }
    fun runAction(test: Boolean) {
        if (busy) return
        busy = true
        error = ""
        val input = draft.input
        val limit = count
        scope.launch {
            try {
                if (test) {
                    val mode = if (reader) WebMode.READ else WebMode.SEARCH
                    val query = mode.query(input, Protocol.CHAT)
                    val access = withContext(Dispatchers.IO) { draft.resolve() }
                    results = vm.app.api.lookup(access, query, limit).map { it.ref }
                } else {
                    val next = withContext(Dispatchers.IO) { WebConfig(search.resolve(), read.resolve(), limit) }
                    vm.app.saveWeb(next)
                    vm.app.report("联网配置已保存")
                    vm.navigateBack()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.explain() }
            finally { busy = false }
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopBackBar("联网搜索服务", onBack = { vm.navigateBack() })
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip(!reader, { reader = false; error = "" }, { Text("外部搜索") }, enabled = !busy)
            FilterChip(reader, { reader = true; error = "" }, { Text("网页抓取") }, enabled = !busy)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Panel {
                Box {
                    OutlinedButton({ menu = true }, Modifier.fillMaxWidth(), enabled = !busy) {
                        Text("服务 · ${service.title}  ▾")
                    }
                    DropdownMenu(menu, { menu = false }) {
                        WebService.entries.filter { it.reader == reader }.forEach { option ->
                            DropdownMenuItem(text = { Text(option.title) }, onClick = {
                                if (service != option) {
                                    draft.access = if (option == draft.saved.service) draft.saved else WebAccess(option)
                                    draft.key = ""
                                    draft.clear = false
                                    error = ""
                                }
                                menu = false
                            })
                        }
                    }
                }
                Field("完整接口地址", current.endpoint) { value ->
                    if (!busy && value.trim() != current.endpoint) {
                        if (draft.key.isNotBlank()) {
                            draft.key = ""
                            error = "地址已变更，已清空待保存的密钥，请重新填写"
                        }
                        draft.access = current.copy(endpoint = value.trim())
                    }
                }
                service.guide?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                OutlinedTextField(draft.key, { draft.key = it }, enabled = !busy && !draft.clear,
                    modifier = Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    label = { Text(if (draft.saved.secret.isBlank() || draft.saved.binding != current.binding) "API 密钥" else "留空保留原密钥") })
                if (draft.saved.secret.isNotBlank()) Toggle("清除原密钥", draft.clear) { if (!busy) draft.clear = it }
                if (!reader) {
                    Text("最多 $count 条结果")
                    NyxSlider(count.toFloat(), { count = it.toInt() }, steps = 8, valueRange = 1f..10f, enabled = !busy)
                }
                if (service.custom) {
                    Text("规则由隔离的 JavaScript 执行。request 阶段返回 POST 的 JSON，response 阶段解析 raw 原文。可用 input 和 limit，密钥单独放入 Bearer 请求头。只使用可信规则。", style = MaterialTheme.typography.bodySmall)
                    Field("JavaScript 函数体", current.rule, true) {
                        if (!busy) draft.access = current.copy(rule = it.take(16000))
                    }
                }
            }
            Panel {
                Field(if (reader) "测试网址" else "测试关键词", draft.input) { if (!busy) draft.input = it }
                Text("测试会发起真实请求，可能计费。", style = MaterialTheme.typography.bodySmall)
                OutlinedButton({ runAction(true) }, enabled = !busy) { Text(if (reader) "测试读取" else "测试搜索") }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotEmpty()) Text(error, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
        Button({ runAction(false) }, Modifier.fillMaxWidth().padding(16.dp), enabled = !busy) { Text("保存联网配置") }
    }
    if (results.isNotEmpty()) Sheet("测试结果", { results = emptyList() }) { SourceList(results) }
}
