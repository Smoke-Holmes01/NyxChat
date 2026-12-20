package io.nyxchat.android

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.material3.*
import androidx.core.content.edit
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.flow.MutableStateFlow

// These switches are meaningful only for this installation. Never include them in a ZIP.
internal class TaskSettings(context: Context) {
    private val local = context.getSharedPreferences("task-display", Context.MODE_PRIVATE)
    val overlay = MutableStateFlow(local.getBoolean("overlay", false))
    val promoted = MutableStateFlow(local.getBoolean("promoted", false))

    fun overlay(value: Boolean) {
        local.edit { putBoolean("overlay", value) }
        overlay.value = value
    }
    fun promote(value: Boolean) {
        local.edit { putBoolean("promoted", value) }
        promoted.value = value
    }
}

@Composable
internal fun BackgroundSettings(app: NyxApp) {
    val context = LocalContext.current
    val manager = context.getSystemService(NotificationManager::class.java)
    val power = context.getSystemService(PowerManager::class.java)
    val local = app.taskSettings
    val overlay by local.overlay.collectAsState()
    val promoted by local.promoted.collectAsState()
    var permitted by remember { mutableStateOf(false) }
    var notifications by remember { mutableStateOf(false) }
    var unrestricted by remember { mutableStateOf(false) }
    var live by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        permitted = Settings.canDrawOverlays(context)
        if (!permitted && overlay) local.overlay(false)
        notifications = manager.areNotificationsEnabled()
        unrestricted = power.isIgnoringBatteryOptimizations(context.packageName)
        if (Build.VERSION.SDK_INT >= 36) live = manager.canPostPromotedNotifications()
        onPauseOrDispose {}
    }
    val uri = Uri.fromParts("package", context.packageName, null)
    fun open(intent: Intent) {
        for (target in listOf(intent, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri), Intent(Settings.ACTION_SETTINGS))) {
            try {
                context.startActivity(target)
                return
            } catch (_: RuntimeException) { /* Vendor ROMs may omit individual settings pages. */ }
        }
        app.report("请在系统设置中打开 NyxChat 应用信息")
    }
    @Composable fun note(value: String) {
        Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (!notifications) TextButton({
        open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }) { Text("通知未开启 · 去系统设置") }
    if (Build.VERSION.SDK_INT >= 36) {
        Toggle("请求突出显示待处理提醒", promoted) { local.promote(it) }
        if (promoted && !live) {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            if (intent.resolveActivity(context.packageManager) != null) {
                TextButton({ open(intent) }) { Text("管理系统实时更新权限") }
            } else note("系统未提供实时更新入口。开启通知后，待处理任务仍会显示在通知栏。")
        }
    }
    HorizontalDivider(color = LocalNyxTokens.current.cardBorder)
    Toggle("后台任务悬浮窗", overlay && permitted) { enabled ->
        if (enabled && !Settings.canDrawOverlays(context)) {
            open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri))
        } else local.overlay(enabled)
    }
    note(if (!permitted) "系统授权后请返回开启。"
        else "点按展开，拖动移位，锁屏隐藏。")
    TextButton({ open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }) {
        Text(if (unrestricted) "电池优化 · 已豁免" else "管理电池优化")
    }
}
