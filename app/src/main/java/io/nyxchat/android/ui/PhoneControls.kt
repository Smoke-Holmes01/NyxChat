package io.nyxchat.android

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PhoneControls(vm: Workspace, owner: Assistant) {
    val phone = vm.engine.phone
    val connection = phone.connection.collectAsState().value
    val permit by phone.permit.collectAsState()
    val options by vm.options.collectAsState()
    val active by vm.engine.active.collectAsState()
    val chat = vm.initial
    var disclose by remember { mutableStateOf(false) }
    val eligible = chat.assistant == owner.id && options.background && chat.id !in active && permit == null
    var choosing by remember(connection, chat.id, eligible) { mutableStateOf(false) }
    var target by remember(connection, chat.id, eligible) { mutableStateOf<PhoneApp?>(null) }
    SectionTitle("设备协助")
    Panel {
        Text("仅限当前会话下一条手动消息，每个动作都要你确认。授权最多保留 5 分钟。")
        if (connection == null) {
            Text("服务未连接。若系统已开启，请尝试关闭后重新开启 NyxChat 无障碍服务，再重新选择应用和操作。",
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton({ disclose = true }) { Text("了解并开启无障碍服务") }
        } else {
            Text("系统服务已开启 · 不会自动执行任务", style = MaterialTheme.typography.bodySmall)
            if (permit != null) {
                Text("已选择 ${permit?.app?.label}")
                TextButton({ phone.revoke() }) { Text("撤销本次授权") }
            } else if (chat.assistant != owner.id) {
                Text("请先切到此助手的会话，再从加号菜单打开扩展功能。")
            } else if (!options.background) {
                Text("切换到其他应用时需要保持请求。请先在设置中开启「允许后台生成」。")
            } else {
                Button({ choosing = true }, enabled = chat.id !in active) { Text("选择协助应用") }
            }
            TextButton({ disclose = true }) { Text("权限说明与系统设置") }
        }
    }
    if (disclose) Sheet("设备协助权限", { disclose = false }, "我了解，前往系统设置", {
        disclose = false
        try {
            vm.app.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) { vm.app.report("请在系统无障碍设置中查找 NyxChat") }
    }) {
        Text("系统无障碍服务可以查看当前界面内容、截取窗口、操作控件、输入文字和执行系统导航。开启后仍需回到这里选择应用和允许的动作。")
        Text("只有你同意分享的界面文字或截图才会交给当前对话模型。分享内容会用于本轮后续请求。模型回复可能复述内容，并随聊天和备份保留。")
        Text("请勿用于账号、银行、支付或其他敏感页面。页面识别可能遗漏敏感信息，请仔细检查预览。已执行的操作无法靠撤回消息恢复。")
        Text("可在确认栏或聊天页停止，锁屏或切换会话会撤销本次授权。可随时在系统无障碍设置中关闭服务。")
    }
    if (choosing) {
        var apps by remember { mutableStateOf<List<PhoneApp>?>(null) }
        var search by remember { mutableStateOf("") }
        LaunchedEffect(Unit) { apps = withContext(Dispatchers.IO) { vm.app.phoneApps() } }
        Sheet("选择协助应用", { choosing = false }) {
            Text("仅列出可启动的非系统应用。应用列表只在本机展示。")
            Field("搜索应用或包名", search) { search = it }
            val filtered = apps.orEmpty().filter { it.label.contains(search, true) || it.pkg.contains(search, true) }
            if (apps == null) LinearProgressIndicator() else if (filtered.isEmpty()) Text("没有符合条件的应用")
            for (item in filtered.take(60)) {
                OutlinedButton({ choosing = false; target = item }, Modifier.fillMaxWidth()) {
                    Column { Text(item.label); Text(item.pkg, style = MaterialTheme.typography.bodySmall) }
                }
            }
            if (filtered.size > 60) Text("请搜索应用名称以缩小范围。")
        }
    }
    target?.let { app ->
        var selected by remember(app) { mutableStateOf(emptySet<PhoneTool>()) }
        Sheet("选择本次操作", { target = null }, "仅授权下一条消息", {
            try {
                if (chat.id in vm.engine.active.value || vm.initial.id != chat.id || chat.assistant != owner.id ||
                    vm.initial.assistant != owner.id || !vm.options.value.background)
                    throw Problem("请回到当前会话，等待生成结束")
                vm.app.checkUnlocked()
                phone.arm(chat, app, selected, connection)
                target = null
                vm.page = Page.CHAT
            } catch (e: Exception) { vm.app.report(e.explain()) }
        }) {
            Text("${owner.name} · ${app.label}\n${app.pkg}")
            Text("本轮暂停其他工具。请关闭聊天联网，使用支持工具调用的模型。截图还需要图片输入能力。")
            Text("每次先在聊天中审批，再按确认栏提示操作。页面文字和截图经预览后才会发送。")
            for (tool in PhoneTool.entries) {
                if (tool == PhoneTool.CAPTURE && Build.VERSION.SDK_INT < 34) {
                    Text("单窗口截图需要 Android 14 及以上。", style = MaterialTheme.typography.bodySmall)
                    continue
                }
                val enabled = tool in selected
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(enabled, role = Role.Switch) { on ->
                    selected = when {
                        on && tool.requiresTree -> selected + PhoneTool.READ + tool
                        on -> selected + tool
                        tool == PhoneTool.READ -> selected.filterNot { it.requiresTree || it == tool }.toSet()
                        else -> selected - tool
                    }
                }, verticalAlignment = Alignment.CenterVertically) {
                    Text(tool.title, Modifier.weight(1f))
                    Switch(enabled, null)
                }
            }
            Text("控件操作会一同选择读取文字。通知栏只展开给你查看。请勿批准登录、付款、转账或涉及敏感信息的操作。")
        }
    }
}

@Composable
internal fun PhoneBanner(vm: Workspace, chat: Chat) {
    val permit by vm.engine.phone.permit.collectAsState()
    val item = permit?.takeIf { it.chat == chat.id && it.owner == chat.assistant } ?: return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("设备协助 · ${item.app.label} · 仅本轮", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
        TextButton({ vm.engine.phone.revoke(item) }) { Text("停止协助") }
    }
}
