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

import androidx.compose.ui.text.input.PasswordVisualTransformation

@Composable
fun McpPanel(vm: Workspace, owner: Assistant) {
    val servers = remember(owner.mcp) { owner.servers() }
    var adding by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var login by remember(owner.id) { mutableStateOf<McpServer?>(null) }
    var logout by remember(owner.id) { mutableStateOf<McpServer?>(null) }
    val pending by vm.app.mcpSignIn.waiting.collectAsState()
    var remove by remember { mutableStateOf<McpServer?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var allow by remember { mutableStateOf<Pair<McpServer, McpTool>?>(null) }
    val scope = rememberCoroutineScope()
    fun persist(edit: (List<McpServer>) -> List<McpServer>) {
        vm.app.db.runInTransaction {
            val current = vm.dao.assistant(owner.id) ?: throw Problem("助手已不可用")
            vm.dao.publishExtensions(current.servers(edit(current.servers())))
        }
    }
    fun replace(old: McpServer, edit: (McpServer) -> McpServer) {
        vm.engine.run { persist { it.replaceServer(old, edit) } }
    }
    fun modify(server: McpServer, tool: McpTool, edit: (McpTool) -> McpTool) {
        replace(server) { s -> s.copy(tools = s.tools.map { if (it.name == tool.name) edit(it) else it }) }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("服务器 · ${servers.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton({ importing = true; adding = true }) { Text("导入") }
        FilledTonalButton({ importing = false; adding = true }) { Text("+ 添加") }
    }
    if (servers.isEmpty()) Panel {
        Column(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(NyxIcons.LinkMcp, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
            Text("还没有 MCP 服务器", style = MaterialTheme.typography.titleMedium)
            Text("支持流式 HTTP、SSE 和 JSON 导入", style = MaterialTheme.typography.bodySmall)
        }
    }
    Text("账号与配置全局共享，开关仅影响当前助手。", style = MaterialTheme.typography.bodySmall)
    pending?.takeIf { it.owner == owner.id }?.let { wait ->
        Panel {
            Text(if (wait.exchanging) "正在完成 MCP 授权…" else "正在等待浏览器授权…")
            if (!wait.exchanging) TextButton({ vm.app.mcpSignIn.cancelLogin() }) { Text("取消本次登录") }
        }
    }
    servers.forEach { server ->
        key(server.id) {
            var expanded by remember { mutableStateOf(false) }
            Panel {
                Toggle(server.name, server.enabled) { on -> replace(server) { it.copy(enabled = on) } }
                Text((if (server.legacy) "SSE" else "流式 HTTP") + " · " + server.url, style = MaterialTheme.typography.bodySmall)
                if (server.address().isHttps && server.headers.isEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        if (server.loginId != null) Text("OAuth 已连接", style = MaterialTheme.typography.bodySmall)
                        TextButton({ login = server }, enabled = pending == null && busy == null) {
                            Text(if (server.loginId == null) "OAuth 登录" else "重新授权")
                        }
                        if (server.loginId != null) TextButton({ logout = server }) { Text("断开授权") }
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(enabled = busy == null, onClick = {
                        busy = server.id
                        scope.launch {
                            try {
                                val found = vm.app.api.discover(server, vm.app.mcpAccounts.access(owner.id, server))
                                withContext(vm.engine.serial) {
                                    persist { it.replaceServer(server) { previous -> previous.refreshed(found) } }
                                }
                                expanded = true
                                vm.app.report("已发现 ${found.size} 个工具")
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { vm.app.report(e.explain()) }
                            finally { busy = null }
                        }
                    }) { Text(if (busy == server.id) "连接中…" else "获取工具") }
                    TextButton({ expanded = !expanded }) { Text(if (expanded) "收起" else "已启用 ${server.tools.count { it.enabled }}/${server.tools.size}") }
                    TextButton({ remove = server }) { Text("移除") }
                }
                if (expanded) {
                    var filter by remember { mutableStateOf("") }
                    val matches = server.tools.filter {
                        it.name.contains(filter.trim(), true) || it.description.contains(filter.trim(), true)
                    }
                    if (server.tools.isNotEmpty()) {
                        Field("搜索 ${server.name} 的工具", filter) { filter = it }
                        if (filter.isNotEmpty()) TextButton({ filter = "" }) {
                            Text("清除筛选 · ${matches.size}/${server.tools.size}")
                        }
                        if (matches.isEmpty()) Text("没有匹配的工具")
                    } else Text("暂无工具，请获取工具列表")
                    matches.forEach { tool ->
                        HorizontalDivider()
                        Toggle(tool.name, tool.enabled) { on -> modify(server, tool) { it.copy(enabled = on, approve = true) } }
                        Text(tool.description, style = MaterialTheme.typography.bodySmall)
                        if (tool.enabled) Toggle("每次批准", tool.approve) { on ->
                            if (on) modify(server, tool) { it.copy(approve = true) } else allow = server to tool
                        }
                    }
                }
            }
        }
    }
    if (adding) McpImport(owner, importing, { adding = false }) { value ->
        vm.engine.run { persist { it + value } }
        adding = false
    }
    login?.let { server -> McpLoginSheet(vm, owner.id, server) { login = null } }
    logout?.let { server ->
        Sheet("断开 ${server.name} 的授权？", { logout = null }, "断开", {
            if (pending?.owner == owner.id && pending?.serverId == server.id) vm.app.mcpSignIn.cancelLogin()
            vm.engine.run { vm.app.mcpAccounts.disconnect(owner.id, server, remove = false) }
            logout = null
        }) {
            Text("将删除共享登录令牌，停用服务并清空工具。已发出的请求可能继续执行。如需撤销云端授权，请到授权方的账号设置中操作。")
        }
    }
    remove?.let { item ->
        Sheet("移除 ${item.name}？", { remove = null }, "移除", {
            if (pending?.owner == owner.id && pending?.serverId == item.id) vm.app.mcpSignIn.cancelLogin()
            vm.engine.run { vm.app.mcpAccounts.disconnect(owner.id, item, remove = true) }
            remove = null
        }) { Text("所有助手将失去这台服务器的工具和凭据。") }
    }
    allow?.let { (server, tool) ->
        Sheet("允许自动执行？", { allow = null }, "允许此工具", {
            modify(server, tool) { it.copy(approve = false) }
            allow = null
        }) {
            Text(server.url)
            Text(tool.description)
            Text("参数定义", style = MaterialTheme.typography.labelMedium)
            Text(tool.schema.toString(), style = MaterialTheme.typography.bodySmall)
            Text("启用此服务的助手将能直接调用 ${server.name} 的 ${tool.name}。参数可能包含聊天内容，服务端的写入或其他操作可能无法撤销。只对可信的只读工具开启。")
        }
    }
}

@Composable
private fun McpImport(owner: Assistant, importing: Boolean, close: () -> Unit, save: (List<McpServer>) -> Unit) {
    var bulk by remember { mutableStateOf(importing) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var sse by remember { mutableStateOf(false) }
    var data by remember(bulk) { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Sheet("添加 MCP 服务", close, "添加", {
        if (!working) {
            working = true
            scope.launch {
                try {
                    val selected = withContext(Dispatchers.IO) {
                        val raw = if (bulk) parseServers(data) else listOf(McpServer(name.trim(), url.trim(), sse, data.trim()))
                        val sealed = raw.map { it.address(); it.credentials(false) }
                        owner.servers(owner.servers() + sealed)
                        sealed
                    }
                    save(selected)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = (e as? Problem)?.detail ?: "请检查 JSON、服务名和请求头" }
                finally { working = false }
            }
        }
    }) {
        Toggle("批量导入 JSON", bulk) { if (!working) bulk = it }
        if (!bulk) {
            Field("服务名", name) { if (!working) name = it }
            Field("HTTPS 地址", url) { if (!working) url = it }
            Toggle("旧版 SSE（默认流式 HTTP）", sse) { if (!working) sse = it }
        }
        Text(if (bulk) """示例 {"mcpServers":{"demo":{"url":"https://example.org/mcp","type":"http"}}}"""
            else """可选请求头示例 {"Authorization":"Bearer …"}""", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(data, { if (!working) data = it.take(100001) }, label = { Text(if (bulk) "粘贴配置" else "请求头 JSON") },
            visualTransformation = PasswordVisualTransformation(), maxLines = 5)
        Text("请求头加密存储，完整 ZIP 会包含明文请求头。使用 OAuth 时请留空，添加 HTTPS 服务后选择登录。添加不会自动连接或授权。", style = MaterialTheme.typography.bodySmall)
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
    }
}
