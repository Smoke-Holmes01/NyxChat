package io.nyxchat.android

import android.os.Bundle
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*

// Pending input belongs to a live tab. Keep it in the activity ViewModel only,
// never in saved instance state, a backup or a command history.
internal class TerminalTabs(private val client: TerminalClient, private val scope: CoroutineScope) {
    var result by mutableStateOf<Bundle?>(null)
        private set
    val selected get() = result?.getString("id").orEmpty()
    var error by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    val commands = mutableStateMapOf<String, String>()
    private var revision = 0

    private fun accept(bundle: Bundle) {
        result = bundle
        val ids = bundle.getStringArrayList("ids").orEmpty()
        commands.keys.filter { it !in ids }.forEach { commands.remove(it) }
        error = ""
    }

    fun send(op: String, id: String = "", group: String? = null, value: String? = null) {
        if (busy) return
        busy = true
        revision++
        scope.launch {
            try {
                accept(client.call(op, id, group, value))
                if (op == "input" && value == commands[id]?.plus("\n")) commands.remove(id)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "终端连接失败" }
            finally { busy = false }
        }
    }

    suspend fun refresh(resuming: Boolean = false) {
        if (busy || !resuming && error.isNotEmpty()) return
        // An older status reply must not undo a completed tab switch or close.
        val request = revision
        try {
            val id = selected
            val data = if (resuming && id.isNotEmpty()) {
                val latest = client.call()
                if (latest.getString("id") == id || id !in latest.getStringArrayList("ids").orEmpty()) latest
                else client.call(id = id)
            } else client.call(id = id)
            if (request == revision) accept(data)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (request == revision) error = e.message ?: "终端连接失败"
        }
    }
}

@Composable
fun TerminalScreen(vm: Workspace) {
    val tabs = vm.terminalTabs
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, tabs) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            tabs.refresh(resuming = true)
            while (isActive) {
                delay(500)
                tabs.refresh()
            }
        }
    }
    val data = tabs.result
    val selected = tabs.selected
    val commands = tabs.commands
    val error = tabs.error
    val busy = tabs.busy
    var confirm by remember(selected) { mutableStateOf("") }
    var notices by remember { mutableStateOf(false) }
    val ready = data?.getBoolean("ready") == true
    val color = MaterialTheme.colorScheme
    val tokens = LocalNyxTokens.current
    Column(Modifier.fillMaxSize()) {
        TopBackBar(
            title = "Linux 终端",
            onBack = vm::navigateBack,
            trailing = {
                TextButton({ notices = true }) { Text("组件许可") }
                if (ready) {
                    Spacer(Modifier.width(4.dp))
                    FilledTonalButton(
                        onClick = { tabs.send("spawn", "") },
                        enabled = !busy,
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = tokens.lavender,
                            contentColor = tokens.onLavender,
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Text("+ 新建终端", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
        )
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Column(Modifier.weight(1f).padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (error.isNotEmpty()) Panel {
                Text(error, color = color.error)
                TextButton({ tabs.send("status") }, enabled = !busy) { Text("重新连接") }
            }
            if (!ready) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Panel {
                        Text("Ubuntu 24.04 LTS", style = MaterialTheme.typography.titleMedium)
                        Text(if (busy) "正在下载、校验并解压…" else "下载约 30 MB · 支持 APT、Python 和 Node.js", style = MaterialTheme.typography.bodyMedium)
                        Button(
                            onClick = { tabs.send("install") },
                            enabled = !busy && data != null,
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = tokens.lavender, contentColor = tokens.onLavender),
                        ) { Text("安装 Ubuntu", fontWeight = FontWeight.SemiBold) }
                    }
                    Text(
                        "命令可联网，PRoot 不能完全隔离应用数据。请仅运行可信命令。",
                        style = MaterialTheme.typography.bodySmall,
                        color = color.onSurfaceVariant,
                    )
                }
            } else {
                val ids = data.getStringArrayList("ids").orEmpty()
                val names = data.getStringArrayList("names").orEmpty()
                val selectedJob = data.getString("command")
                val group = data.getString("scope")
                val finished = data.containsKey("exit")
                val running = !finished && !data.getBoolean("stopped") && selected.isNotBlank()
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for ((i, id) in ids.withIndex()) {
                        val isSelected = id == selected
                        Surface(
                            onClick = { tabs.send("status", id) },
                            shape = RoundedCornerShape(50),
                            color = if (isSelected) tokens.lavender else tokens.glassSurfaceStrong,
                            border = if (isSelected) null else BorderStroke(1.dp, glassBorderBrush(tokens)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(if (isSelected) tokens.onLavender else color.primary)
                                )
                                Text(
                                    names[i],
                                    color = if (isSelected) tokens.onLavender else color.onSurface,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                    Surface(
                        onClick = { tabs.send("spawn", "") },
                        shape = CircleShape,
                        color = tokens.glassSurfaceStrong,
                        border = BorderStroke(1.dp, glassBorderBrush(tokens)),
                        modifier = Modifier.size(34.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(NyxIcons.Plus, contentDescription = "新建终端", tint = color.onSurface, modifier = Modifier.size(16.dp))
                        }
                    }
                }
                if (selected.isEmpty()) {
                    Panel {
                        Text("Linux 已就绪")
                        Text("手动终端共享 /workspace，助手使用独立目录。")
                        Text("最多 6 个进程，服务结束后清空日志。", style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    val status = when {
                        finished -> "退出码 ${data.getInt("exit")}"
                        data.getBoolean("stopped") -> "正在停止"
                        else -> "运行中"
                    }
                    val raw = data.getString("log").orEmpty()
                    val log = remember(raw) { raw.transcript() }
                    key(selected) {
                        val scroll = rememberScrollState()
                        var follow by remember { mutableStateOf(true) }
                        LaunchedEffect(scroll) {
                            snapshotFlow { scroll.isScrollInProgress to scroll.canScrollForward }.collect { (moving, more) ->
                                if (moving) follow = !more
                            }
                        }
                        LaunchedEffect(log, scroll.maxValue) { if (follow) scroll.scrollTo(scroll.maxValue) }
                        Surface(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            shape = RoundedCornerShape(22.dp),
                            color = Color(0xFF22202B),
                            border = BorderStroke(1.dp, Color(0xFF38334C)),
                            contentColor = Color(0xFFEBE6F7),
                        ) {
                            Column(Modifier.fillMaxSize()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Color(0xFF2B2836))
                                        .padding(horizontal = 14.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFFCDB3FF))
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "Ubuntu · PRoot · " + (if (group == "manual") "手动终端" else "助手环境"),
                                        color = Color(0xFFBDB5D2),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.5.sp,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        status,
                                        color = if (finished) Color(0xFF8BE3AE) else Color(0xFFCDB3FF),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                                HorizontalDivider(color = Color(0xFF38334C))
                                if (selectedJob != null) {
                                    SelectionContainer {
                                        Text(
                                            selectedJob,
                                            color = Color(0xFFCDB3FF),
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(Color(0xFF262332))
                                                .heightIn(max = 80.dp)
                                                .verticalScroll(rememberScrollState())
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                        )
                                    }
                                    HorizontalDivider(color = Color(0xFF342F46))
                                }
                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                    SelectionContainer(Modifier.fillMaxSize()) {
                                        Text(
                                            log.ifEmpty { "等待输出…" },
                                            fontFamily = FontFamily.Monospace,
                                            color = Color(0xFFEBE6F7),
                                            fontSize = 13.sp,
                                            lineHeight = 19.sp,
                                            modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(14.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        @Composable
                        fun ActionPill(
                            label: String,
                            bg: Color = tokens.glassSurfaceStrong,
                            fg: Color = color.onSurface,
                            bordered: Boolean = true,
                            onClick: () -> Unit,
                        ) {
                            Surface(
                                onClick = onClick,
                                shape = RoundedCornerShape(50),
                                color = bg,
                                border = if (bordered) BorderStroke(1.dp, glassBorderBrush(tokens)) else null,
                            ) {
                                Text(
                                    label,
                                    color = fg,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                )
                            }
                        }
                        if (running && selectedJob == null) {
                            ActionPill("Ctrl+C") { tabs.send("input", selected, value = "\u0003") }
                            ActionPill("Ctrl+D") { tabs.send("input", selected, value = "\u0004") }
                        }
                        if (running) {
                            ActionPill("停止进程", bg = tokens.softErrorBg, fg = tokens.softErrorFg, bordered = false) { confirm = "停止" }
                        }
                        if (group != "manual" && group != null) {
                            ActionPill("在此环境新建") { tabs.send("spawn", "", group) }
                        }
                        ActionPill("复制日志") { copyText(vm.app, log) }
                        ActionPill("关闭标签", bg = tokens.glassTint, fg = color.primary) {
                            if (finished) tabs.send("close", selected) else confirm = "关闭"
                        }
                    }
                    if (selectedJob == null && running) {
                        val input = commands[selected].orEmpty()
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = tokens.glassSurfaceStrong,
                            border = BorderStroke(1.dp, glassBorderBrush(tokens)),
                            shadowElevation = if (tokens.isDark) 0.dp else 3.dp,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                TextField(
                                    value = input,
                                    onValueChange = { commands[selected] = it.take(4095).trimEnd { c -> c.isHighSurrogate() } },
                                    placeholder = { Text("输入 shell 命令…", color = color.onSurfaceVariant) },
                                    maxLines = 3,
                                    colors = TextFieldDefaults.colors(
                                        focusedContainerColor = Color.Transparent,
                                        unfocusedContainerColor = Color.Transparent,
                                        focusedIndicatorColor = Color.Transparent,
                                        unfocusedIndicatorColor = Color.Transparent,
                                    ),
                                    modifier = Modifier.weight(1f),
                                )
                                Surface(
                                    onClick = { tabs.send("input", selected, value = input + "\n") },
                                    enabled = !busy,
                                    shape = CircleShape,
                                    color = tokens.lavender,
                                    border = BorderStroke(1.dp, tokens.glassHighlightTop),
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(NyxIcons.ArrowUp, contentDescription = "执行", tint = tokens.onLavender, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (notices) Sheet("组件许可", { notices = false }) {
        Text("PRoot · Termux 31352295 · GPL-2.0-or-later\ntalloc 2.4.3 · LGPL-3.0-or-later\nUbuntu Base 24.04 LTS · 各组件许可见 /usr/share/doc")
        Text("许可文本位于主应用 APK 的 assets/linux，源码版本和构建指令见工程 tools/build_terminal.py。")
        Text("终端内的不同标签和 Linux 目录不构成强安全隔离，请勿执行不受信任的命令。")
    }
    if (confirm.isNotBlank()) Sheet("${confirm}当前终端？", { confirm = "" }, "确认", {
        tabs.send(if (confirm == "关闭") "close" else "stop", selected)
        confirm = ""
    }) { Text("将结束当前标签的进程和子进程。已写入的文件会保留，关闭标签后不再保留日志。") }
}
