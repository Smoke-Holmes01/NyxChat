package io.nyxchat.android

import androidx.compose.foundation.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import kotlinx.serialization.json.*
import kotlin.math.abs

@Composable
fun ToolSettings(vm: Workspace) {
    val owners by vm.assistants.collectAsState()
    val owner = owners.find { it.id == vm.toolOwner } ?: return
    var problem by remember { mutableStateOf("") }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            withContext(vm.engine.serial) { vm.app.db.runInTransaction { vm.dao.prepareExtensions() } }
            ready = true
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { problem = e.explain() }
    }
    if (!ready) {
        Column {
            TopBackBar("扩展功能", onBack = { vm.navigateBack() })
            if (problem.isNotBlank()) Text(problem, Modifier.padding(16.dp))
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        return
    }
    if (vm.pickingExtensions) {
        AssistantExtensions(vm, owner)
        return
    }
    val labels = listOf("本地工具", "Skill", "MCP")
    val pager = rememberPagerState(initialPage = vm.toolTab) { labels.size }
    val scope = rememberCoroutineScope()
    var choose by remember { mutableStateOf(false) }
    LaunchedEffect(pager.settledPage) { vm.toolTab = pager.settledPage }
    Column(Modifier.fillMaxSize()) {
        TopBackBar("扩展功能", onBack = { vm.navigateBack() }, trailing = {
            Box {
                TextButton({ choose = true }) {
                    Text("切换助手")
                    Icon(NyxIcons.ChevronDown, null, Modifier.size(16.dp))
                }
                DropdownMenu(choose, { choose = false }) {
                    owners.forEach { assistant ->
                        DropdownMenuItem(text = { Text((if (assistant.id == owner.id) "✓ " else "") + assistant.name) },
                            onClick = { choose = false; vm.toolOwner = assistant.id })
                    }
                }
            }
        })
        PrimaryTabRow(selectedTabIndex = pager.currentPage, containerColor = androidx.compose.ui.graphics.Color.Transparent) {
            labels.forEachIndexed { index, label ->
                Tab(pager.currentPage == index, { scope.launch { pager.animateScrollToPage(index) } },
                    text = { Text(label) })
            }
        }
        HorizontalPager(pager, Modifier.weight(1f), verticalAlignment = Alignment.Top) { page ->
            key(owner.id) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (page) {
                        0 -> LocalTools(vm, owner)
                        1 -> SkillsPanel(vm, owner)
                        2 -> McpPanel(vm, owner)
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalTools(vm: Workspace, owner: Assistant) {
    val enabled = remember(owner.enabledTools) { owner.localTools() }
    val context = LocalContext.current
    Text("逐次确认后执行，参数与结果随聊天备份。", style = MaterialTheme.typography.bodySmall)
    Panel {
        LocalTool.entries.forEach { tool ->
            Toggle(tool.title, tool in enabled) { value ->
                vm.engine.run {
                    val current = vm.dao.assistant(owner.id) ?: return@run
                    val list = current.localTools()
                    vm.dao.put(current.withTools(if (value) list + tool else list - tool))
                }
            }
            if (tool in enabled) Text(tool.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (tool == LocalTool.USAGE && tool in enabled) TextButton({
                try { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                catch (_: RuntimeException) { vm.app.report("请在系统设置里允许使用情况访问权限") }
            }) { Text("前往系统授权") }
        }
    }
    Text("每次最多 8 个工具、6 轮调用，可能额外计费。", style = MaterialTheme.typography.bodySmall)
    PhoneControls(vm, owner)
}

@Composable
fun ApprovalCard(vm: Workspace, approval: Approval, reopenRequest: Int = 0) = key(approval.token) {
    var show by remember(vm.approvalRoute, reopenRequest) { mutableStateOf(true) }
    var reject by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    val readClip = approval.call.name == LocalTool.READ_CLIP.id
    var clip by remember { mutableStateOf<String?>(null) }
    var previewError by remember { mutableStateOf("") }
    var answers by remember { mutableStateOf(approval.questions.map { "" }) }
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) vm.engine.answer(approval, Answer(true))
        else vm.engine.answer(approval, Answer(false, "未获得日历权限"))
    }
    fun submit() {
        if (reject) vm.engine.answer(approval, Answer(false, reason))
        else if (readClip && clip == null) {
            try {
                clip = previewClipboard(vm.app)
                previewError = ""
            } catch (e: Exception) {
                previewError = (e as? Problem)?.detail ?: "读取失败，请保持应用在前台"
            }
        } else if (readClip && clip.isNullOrBlank()) vm.app.report("请填写要分享的文字或拒绝调用")
        else if (answers.any { it.isBlank() }) vm.app.report("请逐项填写，或选择拒绝")
        else if (approval.call.name == LocalTool.EVENTS.id &&
            context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED)
            try { permission.launch(Manifest.permission.READ_CALENDAR) }
            catch (_: RuntimeException) { vm.app.report("无法请求日历权限，请检查系统设置") }
        else vm.engine.answer(approval, Answer(true, values = answers, clipboardText = clip))
    }
    if (!show) FilledTonalButton({ show = true }, Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
        Text("待处理 · ${approval.title}")
    }
    if (show) Sheet(approval.title, { show = false; clip = null; previewError = "" }, when {
        reject -> "确认拒绝"
        readClip && clip == null -> "本机预览"
        readClip -> "发送所示文字"
        answers.isNotEmpty() -> "提交回答"
        else -> "仅批准这一次"
    }, { submit() }) {
        val action = PhoneTool.entries.find { it.id == approval.call.name }
        if (action != null) {
            val permit by vm.engine.phone.permit.collectAsState()
            Text("目标 · ${permit?.app?.pkg}\n模型 · ${approval.model}")
            Text("批准后将显示设备确认栏，请按提示切换应用。文字或截图需预览确认后才会发送，操作可能无法撤销。")
        } else if (approval.drawing == null) Text("结果将保存在会话中并返回给 ${approval.model}。5 分钟内有效。", style = MaterialTheme.typography.bodySmall)
        if (approval.questions.isNotEmpty()) {
            approval.questions.forEachIndexed { i, q ->
                Text("${i+1}. $q")
                if (!reject) Field("回答 ${i+1}", answers[i], true) { v ->
                    answers = answers.toMutableList().apply { set(i, v.take(1000)) }
                }
            }
        } else {
            val fileTool = FileTool.entries.find { it.id == approval.call.name }
            val tool = LocalTool.entries.find { it.id == approval.call.name }
            if (approval.drawing != null) {
                val plan = approval.drawing
                Text(plan.destination, style = MaterialTheme.typography.titleMedium)
                Text("确认后将向该绘图服务发送以下内容，可能产生费用。5 分钟内有效。")
                SelectionContainer { Text(plan.prompt) }
                if (plan.refs.isEmpty()) Text("仅使用文字，不附参考图")
                for ((i, pair) in plan.refs.withIndex()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        coil3.compose.AsyncImage(vm.app.pictures.file(pair.first.file), "参考图 ${pair.first.number}",
                            Modifier.size(76.dp))
                        Text("${i+1}. 图 ${pair.first.number} · ${pair.second}", Modifier.padding(start = 10.dp))
                    }
                }
            } else if (approval.call.name == MEMORY_ACTION) {
                val args = approval.call.args
                val action = when (args.string("action")) {
                    "add" -> "新增"
                    "edit" -> "修改"
                    "delete" -> "删除"
                    else -> "未知操作"
                }
                Text("$action「${args.string("title").orEmpty()}」", style = MaterialTheme.typography.titleMedium)
                for ((key, label) in mapOf("newTitle" to "新标题", "category" to "分类",
                    "summary" to "摘要", "aliases" to "别名", "detail" to "详情")) {
                    args.string(key)?.let { Text("$label · ${it.ifBlank { "清空" }}") }
                }
                if (args.string("action") == "delete") Text("删除将立即生效，回退聊天不会恢复这条记忆。", color = MaterialTheme.colorScheme.error)
            } else if (approval.excerpt != null) {
                val part = approval.excerpt
                Text("${part.path} · 起始位置 ${part.offset}", style = MaterialTheme.typography.titleMedium)
                Text("本次仅分享以下片段。请检查是否含有敏感信息。")
                SelectionContainer { Text(part.output.ifEmpty { "（空内容）" }) }
            } else if (fileTool != null) {
                Text(fileTool.description)
                Text(if (fileTool.terminal) "命令可联网，输出会发送给模型。PRoot 不能完全隔离应用数据。请只批准可信命令，正在运行的任务可在终端停止。"
                    else if (fileTool.mutates) "将直接修改当前目录中的文件，回退对话无法撤销。"
                    else "文件内容或目录清单会发送给当前模型并保存在本机聊天记录中。", color = MaterialTheme.colorScheme.error)
            } else if (tool != null) {
                val args = approval.call.args
                when (tool) {
                    LocalTool.READ_CLIP -> {
                        Text("点击本机预览后才读取剪贴板。仅发送你确认的文字，最多 4000 字。请先移除账号、验证码等私人内容。")
                        if (!reject) clip?.let { text ->
                            Field("将发送的文字", text, true) { clip = it.take(CLIP_LIMIT).dropLastWhile { c -> c.isHighSurrogate() } }
                            Text("${text.length} / $CLIP_LIMIT", style = MaterialTheme.typography.labelSmall)
                        }
                        if (previewError.isNotBlank()) Text(previewError, color = MaterialTheme.colorScheme.error)
                    }
                    LocalTool.WRITE_CLIP -> {
                        Text("以下文字将替换当前剪贴板内容。")
                        SelectionContainer { Text(args.textArgument("text")) }
                    }
                    LocalTool.CHART -> ToolChart(args.chartData())
                    LocalTool.CALCULATE -> {
                        Text(tool.description)
                        SelectionContainer { Text(args.textArgument("expression")) }
                    }
                    LocalTool.CREATE_EVENT -> {
                        val draft = args.calendarDraft()
                        val zone = java.time.ZoneId.systemDefault()
                        val format = java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss XXX").withZone(zone)
                        Text(draft.title, style = MaterialTheme.typography.titleMedium)
                        Text("开始  " + format.format(java.time.Instant.ofEpochMilli(draft.start)))
                        Text("结束  " + format.format(java.time.Instant.ofEpochMilli(draft.end)))
                        Text("设备时区 ${zone.id}。将打开系统日历草稿，需在日历中另行确认保存。")
                    }
                    LocalTool.EVENTS -> Text("允许查询接下来 ${args.intArgument("days", 1..31)} 天的日程标题和起止时间，最多 20 项。")
                    LocalTool.USAGE -> Text("允许查询近 ${args.intArgument("days", 1..7)} 天的应用包名和前台使用分钟数，最多 20 项。")
                    else -> Text(tool.description)
                }
            } else Text(action?.detail ?: approval.call.name)
            if (tool == null && approval.excerpt == null && approval.drawing == null && approval.call.args.isNotEmpty() && approval.call.name != MEMORY_ACTION)
                SelectionContainer { Text(approval.call.args.toString(), style = MaterialTheme.typography.bodySmall) }
        }
        if (reject) Field("拒绝原因（选填）", reason, true) { reason = it.take(500) }
        OutlinedButton({ reject = !reject; clip = null; previewError = "" }) { Text(if (reject) "返回审批" else "拒绝调用") }
        TextButton({ vm.engine.stop(approval.chatId, approval.requestId) }) { Text("停止本次生成") }
    }
}

@Composable
internal fun ToolChart(data: ChartData) {
    val ink = MaterialTheme.colorScheme.primary
    val axis = MaterialTheme.colorScheme.outlineVariant
    val accent = MaterialTheme.colorScheme.tertiary
    var selected by remember(data) { mutableIntStateOf(-1) }
    var table by remember(data) { mutableStateOf(false) }
    Text(data.title, style = MaterialTheme.typography.titleMedium)
    Text("${data.label} · ${data.x.size} 个点", style = MaterialTheme.typography.labelMedium, color = ink)
    Text("Y 轴  ${data.low} 至 ${data.high}", style = MaterialTheme.typography.labelSmall)
    Canvas(Modifier.fillMaxWidth().height(176.dp).padding(8.dp)
        .semantics { contentDescription = "${data.label} · ${data.title}" }
        .pointerInput(data) {
            detectTapGestures { tap ->
                selected = data.nearest(tap.x, tap.y, size.width, size.height)
            }
        }) {
        fun y(value: Double) = (size.height * data.row(value)).toFloat()
        fun point(i: Int) = Offset((size.width * data.column(i)).toFloat(), y(data.y[i]))
        for (i in 0..4) {
            val pos = size.height * i / 4
            drawLine(axis, Offset(0f, pos), Offset(size.width, pos))
        }
        if (data.low <= 0 && data.high >= 0) drawLine(axis, Offset(0f, y(0.0)), Offset(size.width, y(0.0)), 2.dp.toPx())
        if (selected >= 0) {
            val x = point(selected).x
            drawLine(accent.copy(alpha = .5f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
        }
        data.y.forEachIndexed { i, _ ->
            val pt = point(i)
            if (data.bars) {
                val width = size.width * .68f / data.x.size
                drawRect(if (i == selected) accent else ink,
                    Offset(pt.x - width / 2, minOf(pt.y, y(0.0))), Size(width, abs(pt.y - y(0.0))))
            } else {
                if (i > 0 && data.kind == "line") drawLine(ink, point(i-1), pt, 2.dp.toPx())
                drawCircle(ink, 3.dp.toPx(), pt)
            }
        }
        if (selected >= 0) drawCircle(accent, 5.dp.toPx(), point(selected))
    }
    Text(if (data.bars) "X 轴按输入顺序排列" else "X 轴  ${data.left} 至 ${data.right}",
        style = MaterialTheme.typography.labelSmall)
    Text(if (selected < 0) "点选图表查看数值" else
        "第 ${selected + 1} 点 · X = ${data.x[selected]} · Y = ${data.y[selected]}",
        style = MaterialTheme.typography.bodyMedium, color = ink)
    FlowRow {
        TextButton({ selected-- }, enabled = selected > 0) { Text("上一点") }
        TextButton({ selected++ }, enabled = selected < data.x.lastIndex) { Text("下一点") }
        TextButton({ table = !table }) { Text(if (table) "收起数据" else "查看数据") }
    }
    if (table) SelectionContainer {
        Text(data.x.indices.joinToString("\n") { "${it + 1}.  X = ${data.x[it]}    Y = ${data.y[it]}" },
            style = MaterialTheme.typography.bodySmall)
    }
}
