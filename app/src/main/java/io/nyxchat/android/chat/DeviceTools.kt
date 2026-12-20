package io.nyxchat.android

import android.app.Application
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Intent
import android.provider.CalendarContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal fun previewClipboard(app: Application): String {
    val clip = app.getSystemService(ClipboardManager::class.java).primaryClip
    return clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()?.takeIf { it.isNotBlank() }
        ?.take(CLIP_LIMIT)?.dropLastWhile { it.isHighSurrogate() }
        ?: throw Problem("剪贴板中没有可读的纯文本，请保持应用在前台")
}

internal suspend fun LocalTool.execute(app: Application?, call: Invocation, answer: Answer): String {
    fun device() = app ?: throw Problem("设备服务不可用")
    val args = call.args
    if (!answer.approved) throw Problem("工具尚未获批")
    validate(call)
    val now = System.currentTimeMillis()
    return when (this) {
        LocalTool.TIME -> ZonedDateTime.now().format(DateTimeFormatter.ofPattern("uuuu-MM-dd EEEE HH:mm:ss XXX VV"))
        LocalTool.ASK -> {
            val questions = call.questions()
            if (answer.values.size != questions.size || answer.values.any { it.isBlank() }) throw Problem("需要回答所有补充问题")
            buildJsonArray {
                questions.forEachIndexed { i, q ->
                    addJsonObject { put("question", q); put("answer", answer.values[i].take(1000)) }
                }
            }.toString()
        }
        LocalTool.CALCULATE -> LocalScript.evaluate("JSON.stringify((" + args.textArgument("expression") + "))")
        LocalTool.CHART -> "已显示图表「${args.chartData().title}」"
        // The clipboard may have changed since preview. Only send the reviewed snapshot.
        LocalTool.READ_CLIP -> answer.reviewedClip()
        LocalTool.WRITE_CLIP -> withContext(Dispatchers.Main.immediate) {
            device().getSystemService(ClipboardManager::class.java).setPrimaryClip(
                ClipData.newPlainText("NyxChat", args.textArgument("text")))
            "已写入剪贴板"
        }
        LocalTool.EVENTS -> withContext(Dispatchers.IO) {
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(uri, now)
            ContentUris.appendId(uri, now + args.intArgument("days", 1..31) * 86400000L)
            val fields = arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.TITLE)
            val zone = java.time.ZoneId.systemDefault()
            device().contentResolver.query(uri.build(), fields, null, null, "begin ASC")?.use { cursor ->
                buildList {
                    while (size < 20 && cursor.moveToNext()) {
                        fun time(i: Int) = java.time.Instant.ofEpochMilli(cursor.getLong(i)).atZone(zone)
                        add("${time(0)} 至 ${time(1)} ${cursor.getString(2).orEmpty().take(180)}")
                    }
                }.joinToString("\n").ifBlank { "所选时段无日程" }
            } ?: throw Problem("日历不可用")
        }
        LocalTool.CREATE_EVENT -> withContext(Dispatchers.Main.immediate) {
            val draft = args.calendarDraft()
            val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, draft.title)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, draft.start)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, draft.end)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { device().startActivity(intent) }
            catch (_: android.content.ActivityNotFoundException) { throw Problem("没有可用的日历应用，未创建日程") }
            "已打开日历草稿，需用户在日历中确认，无法得知是否保存。"
        }
        LocalTool.USAGE -> withContext(Dispatchers.IO) {
            val appOps = device().getSystemService(AppOpsManager::class.java)
            val mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(), device().packageName)
            if (mode != AppOpsManager.MODE_ALLOWED)
                throw Problem("未开启使用情况访问权限，请在扩展功能中前往系统授权")
            val manager = device().getSystemService(UsageStatsManager::class.java)
            manager.queryAndAggregateUsageStats(now - args.intArgument("days", 1..7) * 86400000L, now).values
                .filter { it.totalTimeInForeground > 0 }.sortedByDescending { it.totalTimeInForeground }.take(20)
                .joinToString("\n") { "${it.packageName} 约 ${it.totalTimeInForeground / 60000} 分钟" }
                .ifEmpty { "没有统计数据，请检查使用情况访问权限" }
        }
    }
}
