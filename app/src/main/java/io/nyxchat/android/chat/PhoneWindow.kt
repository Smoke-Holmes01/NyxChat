package io.nyxchat.android

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

internal fun Context.phoneApps(): List<PhoneApp> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return packageManager.queryIntentActivities(intent, 0).mapNotNull { info ->
        val activity = info.activityInfo
        val pkg = activity.packageName
        if (pkg == packageName || !activity.exported || !activity.enabled ||
            activity.applicationInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0)
            return@mapNotNull null
        val name = info.loadLabel(packageManager).toString().filterNot { it.isISOControl() ||
            it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }.take(60)
        PhoneApp(ComponentName(pkg, activity.name), name)
    }.distinctBy { it.pkg }.sortedBy { it.label }
}

internal fun Context.checkUnlocked() {
    if (getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
        !getSystemService(PowerManager::class.java).isInteractive) throw Problem("锁屏时不能使用设备操作")
}

internal data class PhoneNode(val kind: String, val id: String?, val label: String, val bounds: Rect,
    val actions: Set<PhoneTool>) {
    fun describe(index: Int) = buildString {
        append("[$index] $kind")
        if (actions.isNotEmpty()) append(actions.joinToString(",", " (", ")") { it.title })
        if (label.isNotBlank()) append(" $label")
    }
}

internal data class PhoneTree(val rows: List<PhoneNode>) {
    fun describe() = rows.mapIndexed { index, item -> item.describe(index + 1) }.joinToString("\n")
}

internal class PhoneWindow(val windowId: Int, val bounds: Rect, val tree: PhoneTree,
    private val nodes: List<AccessibilityNodeInfo>) {

    fun act(command: PhoneCommand, previous: PhoneTree?): Boolean {
        val i = (command.node ?: throw Problem("缺少控件编号")) - 1
        val current = tree.rows.getOrNull(i) ?: throw Problem("找不到该控件")
        if (tree != previous || command.tool !in current.actions) throw Problem("页面已变化或控件不支持该操作，请重新读取")
        val node = nodes[i]
        if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled || node.isPassword)
            throw Problem("控件已不可用")
        return when (command.tool) {
            PhoneTool.TAP -> node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            PhoneTool.HOLD -> node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
            PhoneTool.SCROLL -> node.performAction(if (command.direction == "forward")
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            PhoneTool.TYPE -> node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, command.text)
            })
            else -> throw Problem("未知控件操作")
        }
    }
}

// Called only in response to a user pressing a confirmation button, never from accessibility events.
internal fun AccessibilityService.phoneWindow(app: PhoneApp, inspect: Boolean = true): PhoneWindow {
    checkUnlocked()
    val applications = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
    val window = applications.singleOrNull { it.isActive && it.isFocused }
        ?: throw Problem("请先切到所选应用的单窗口页面")
    if (applications.size != 1 || Build.VERSION.SDK_INT >= 30 && window.displayId != Display.DEFAULT_DISPLAY)
        throw Problem("请退出分屏或多窗口后再试")
    val bounds = Rect().also(window::getBoundsInScreen)
    val root = window.root ?: throw Problem("当前窗口不可读取")
    if (root.packageName?.toString() != app.pkg) throw Problem("请切换到你选定的应用")
    if (!inspect) return PhoneWindow(window.id, bounds, PhoneTree(emptyList()), emptyList())
    val rows = mutableListOf<PhoneNode>()
    val nodes = mutableListOf<AccessibilityNodeInfo>()
    val queue = java.util.ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    var visited = 0
    var length = 0
    while (!queue.isEmpty()) {
        if (++visited + queue.size > 600) throw Problem("界面过于复杂，无法安全核对")
        val node = queue.remove()
        if (node.packageName?.toString() != app.pkg) throw Problem("界面包含其他应用内容")
        if (node.isPassword || Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive)
            throw Problem("含敏感控件，已拒绝操作")
        if (node.childCount > 600) throw Problem("控件数量过多")
        for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
        if (!node.isVisibleToUser) continue
        val rect = Rect().also(node::getBoundsInScreen)
        if (!rect.intersect(bounds)) continue
        val label = listOfNotNull(node.text, node.contentDescription, node.hintText).distinct()
            .joinToString(" ").trim().replace(Regex("[\\p{Cc}\\p{Cf}]"), " ")
        if (privateField.containsMatchIn(label)) throw Problem("疑似包含敏感信息，已拒绝操作")
        val actions = buildSet {
            if (node.isEnabled) {
                if (node.isClickable) add(PhoneTool.TAP)
                if (node.isLongClickable) add(PhoneTool.HOLD)
                if (node.isScrollable) add(PhoneTool.SCROLL)
                if (node.isEditable) add(PhoneTool.TYPE)
            }
        }
        if (label.isEmpty() && actions.isEmpty()) continue
        val kind = node.className?.toString()?.substringAfterLast('.')?.take(36) ?: "View"
        val row = PhoneNode(kind, node.viewIdResourceName, label.take(240), rect, actions)
        val added = row.describe(rows.size + 1).length + 1
        if (rows.size < 120 && length + added <= 5600) {
            rows.add(row)
            nodes.add(node)
            length += added
        }
    }
    return PhoneWindow(window.id, bounds, PhoneTree(rows), nodes)
}
