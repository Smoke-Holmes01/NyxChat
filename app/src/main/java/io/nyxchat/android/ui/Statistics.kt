package io.nyxchat.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import java.math.BigInteger
import java.time.LocalDate
import java.time.ZoneId

private fun BigInteger?.countLabel() = this?.let { "%,d".format(it) } ?: "—"

internal fun List<Usage>.totals() = tokenSummary().totals()

private fun TokenSummary.totals() =
    "共 ${total.countLabel()} Token · 输入 ${input.countLabel()} · 输出 ${output.countLabel()}"

private fun TokenSummary.cacheLabel(): String {
    val ratio = hitRate ?: return "暂无缓存数据"
    return "缓存命中 ${"%.1f".format(100 * ratio)}% · 复用 ${reused.countLabel()} Token\n" +
        "未命中 ${uncached.countLabel()} Token · 有效记录 $cacheSamples / $count"
}

@Composable
fun StatsScreen(vm: Workspace) {
    val providers by vm.providers.collectAsState()
    val usage by remember { vm.dao.usage() }.collectAsState(emptyList())
    val count by remember { vm.dao.messageCount() }.collectAsState(0)
    val chats by remember { vm.dao.chats() }.collectAsState(emptyList())
    var days by rememberSaveable { mutableIntStateOf(30) }
    var tab by rememberSaveable { mutableStateOf(UsageGroup.MODEL) }
    val calendar by produceState(ZoneId.systemDefault().let { LocalDate.now(it) to it }) {
        while (true) {
            delay(60_000)
            val zone = ZoneId.systemDefault()
            value = LocalDate.now(zone) to zone
        }
    }
    val (today, zone) = calendar
    val report by produceState<UsageReport?>(null, usage, days, calendar, tab) {
        value = withContext(Dispatchers.Default) { usage.report(today, zone, days, tab) }
    }
    val data = report
    Column {
        TopBackBar("使用统计", onBack = vm::navigateBack)
        LazyColumn(Modifier.testTag("usage-report"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text("本机现有 ${chats.size} 段对话 · $count 条消息", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(7, 30, 90, 0).forEach { d ->
                        FilterChip(d == days, { days = d }, { Text(if (d == 0) "全部" else "${d} 天") })
                    }
                }
            }
            if (data == null) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                return@LazyColumn
            }
            item {
                Panel {
                    Text("${data.summary.count} 条用量记录 · ${data.launches} 次冷启动")
                    if (providers.any { it.protocol == Protocol.CHATGPT }) ManagePlan(vm)
                    Text(data.summary.totals(), style = MaterialTheme.typography.titleSmall)
                    Text(data.summary.cacheLabel())
                    Text("按服务商返回的字段分别求和，— 表示未提供。只对有效记录按输入 Token 加权计算命中率。复用量不等于免费额度。删除会话后仍保留用量。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                val hits = data.activity
                var offset by rememberSaveable { mutableIntStateOf(0) }
                val selected = today.minusDays(offset.toLong())
                Panel {
                    Text("最近 91 天 · 完成对话轮数", style = MaterialTheme.typography.titleSmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        repeat(13) { w ->
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                repeat(7) { d ->
                                    val age = 90 - w * 7 - d
                                    val date = today.minusDays(age.toLong())
                                    val n = hits[date] ?: 0
                                    val tint = if (n == 0) MaterialTheme.colorScheme.surfaceContainerHigh
                                        else MaterialTheme.colorScheme.primary.copy(alpha = minOf(1f, 0.22f + 0.09f * n))
                                    val shape = RoundedCornerShape(4.dp)
                                    val outline = if (age == offset) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, shape)
                                        else Modifier
                                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).background(tint)
                                        .then(outline).semantics { contentDescription = "$date · $n 轮" }
                                        .clickable { offset = age })
                                }
                            }
                        }
                    }
                    Text("$selected · 完成 ${hits[selected] ?: 0} 轮", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton({ offset = (offset + 1).coerceAtMost(90) }, enabled = offset < 90) { Text("前一天") }
                        TextButton({ offset = (offset - 1).coerceAtLeast(0) }, enabled = offset > 0) { Text("后一天") }
                        TextButton({ offset = 0 }, enabled = offset > 0) { Text("今天") }
                    }
                    Text("从左上到右下，按列排列。颜色越深表示轮数越多。", style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    UsageGroup.entries.forEach { name ->
                        FilterChip(tab == name, { tab = name }, { Text(name.label) })
                    }
                }
                if (data.groups.isEmpty()) Text("此时段暂无完成请求")
            }
            items(data.groups) { (name, values) ->
                Panel {
                    Text("$name · ${values.count} 次", style = MaterialTheme.typography.titleSmall)
                    Text(values.totals(), style = MaterialTheme.typography.bodySmall)
                    if (values.cacheSamples > 0) Text(values.cacheLabel(), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
fun MetricsSheet(vm: Workspace, message: Message, close: () -> Unit) {
    val results by produceState<List<Usage>>(emptyList(), message.id) {
        value = withContext(Dispatchers.IO) { vm.dao.turnMetrics(message.id) }
    }
    Sheet("回答用量", close) {
        Text(message.source)
        if (message.trace != null) Text("工具步骤 ${message.steps().size} · 已记录 ${results.size} 次模型调用")
        if (results.isEmpty()) Text("暂无详细记录") else {
            val totals = results.tokenSummary()
            Text(totals.totals())
            Text(totals.cacheLabel())
            val ms = results.find { it.request == message.id }?.elapsed
            val output = totals.output?.takeIf { results.all { row -> (row.output ?: -1) >= 0 } }
            if (output == null) Text("部分调用缺少输出用量，无法计算平均速度")
            if (ms != null && ms > 0) {
                Text("总耗时 ${"%.2f".format(ms / 1000.0)} 秒")
                if (output != null) Text("平均输出 ${"%.1f".format(output.toDouble() * 1000.0 / ms)} Token / 秒（含等待）")
            }
        }
    }
}

@Composable
fun AppearanceScreen(vm: Workspace) {
    val o by vm.options.collectAsState()
    val app = vm.app
    Column {
        TopBackBar("聊天外观与字体", onBack = vm::navigateBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel {
                Toggle("显示我的头像和昵称", o.showUser == true) { v -> app.edit { it.copy(showUser = v) } }
            }
            Panel {
                Text("消息字号 · ${o.fontScale ?: 100}%")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (n in listOf(85,100,115,130,150)) FilterChip((o.fontScale ?: 100) == n,
                        { app.edit { it.copy(fontScale = n) } }, { Text("$n%") })
                }
                Toggle("助手头像", o.showAvatar != false) { v -> app.edit { it.copy(showAvatar = v) } }
                Toggle("模型名称", o.showModel != false) { v -> app.edit { it.copy(showModel = v) } }
                Toggle("消息时间", o.showTime == true) { v -> app.edit { it.copy(showTime = v) } }
                Toggle("回答 Token 数", o.showTokens == true) { v -> app.edit { it.copy(showTokens = v) } }
            }
            ReadingSettings(vm, o)
        }
    }
}
