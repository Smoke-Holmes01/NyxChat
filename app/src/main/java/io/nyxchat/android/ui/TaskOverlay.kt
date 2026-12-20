package io.nyxchat.android

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.PowerManager
import android.provider.Settings
import android.text.InputFilter
import android.text.TextUtils
import android.view.*
import android.view.WindowManager.LayoutParams
import android.view.inputmethod.InputMethodManager
import android.widget.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.math.abs

internal class TaskOverlay(private val app: NyxApp, private val scope: CoroutineScope) {
    val enabled = MutableStateFlow(false)
    private val engine get() = app.engine
    private val settings get() = app.taskSettings
    private val power = app.getSystemService(PowerManager::class.java)
    private val lock = app.getSystemService(KeyguardManager::class.java)
    private val context by lazy {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val display = app.getSystemService(android.hardware.display.DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY)
            app.createDisplayContext(display).createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else app
    }
    private val wm by lazy { context.getSystemService(WindowManager::class.java) }
    private val completed = mutableMapOf<String, TaskProgress>()
    private val hidden = mutableSetOf<String>()
    private var selected: String? = null
    private var expanded = false
    private var editing = false
    private var window: OverlayPanel? = null
    private var x = 0
    private var y = 140
    private var sending = false
    private fun available() = enabled.value && settings.overlay.value && power.isInteractive &&
        !lock.isKeyguardLocked && Settings.canDrawOverlays(app)

    fun observe() {
        scope.launch {
            engine.finished.collect { (id, task) ->
                if (available() && task.active.request !in hidden) {
                    completed[id] = task
                    render()
                    launch {
                        delay(60_000)
                        if (completed.remove(id, task)) render()
                    }
                }
            }
        }
        scope.launch {
            combine(enabled, settings.overlay, engine.progress, engine.approvals) { on, permission, tasks, _ ->
                on && permission && tasks.isNotEmpty()
            }.collectLatest { monitor ->
                render()
                // Recheck on unlock and permission changes even during a stalled request.
                while (monitor || completed.isNotEmpty()) {
                    delay(1000)
                    render()
                }
            }
        }
    }

    fun screenOff() {
        completed.clear()
        remove()
    }

    private fun remove() {
        window?.let {
            try { wm.removeViewImmediate(it.root) } catch (_: IllegalArgumentException) { /* Already detached. */ }
        }
        window = null
        editing = false
        expanded = false
        selected = null
    }

    private fun render() {
        val running = engine.progress.value
        completed.entries.removeAll { (id, old) ->
            running[id]?.active?.request?.let { it != old.active.request } == true
        }
        if (hidden.isNotEmpty()) hidden.retainAll((running.values + completed.values).map { it.active.request }.toSet())
        if (settings.overlay.value && !Settings.canDrawOverlays(app)) settings.overlay(false)
        if (!available()) {
            completed.clear()
            remove()
            return
        }
        val tasks = (running + completed).filterValues { it.active.request !in hidden }
        if (tasks.isEmpty()) return remove()
        val previous = tasks.entries.find { it.value.active.request == selected }
        val (id, current) = previous ?: tasks.entries.first()
        if (previous == null) editing = false
        selected = current.active.request
        val approval = engine.approvals.value[id]?.takeIf { it.requestId == selected }
        val attention = when {
            approval == null -> null
            approval.questions.isEmpty() -> "查看审批"
            else -> "回答问题"
        }
        val waiting = tasks.keys.count { it in engine.approvals.value }
        val label = when {
            !expanded && waiting > 0 && attention == null -> "$waiting 项待处理"
            attention != null -> if (approval?.questions.isNullOrEmpty()) "等待审批" else "等待补充回答"
            current.finished -> "回复完成"
            else -> current.active.label
        }
        val details = current.details
        val caption = "NyxChat  ·  " + listOf(label, details).filter(String::isNotEmpty).joinToString("  ")
        val key = listOf(selected, tasks.keys, expanded, editing, current.finished, attention, sending)
        window?.let {
            if (it.key == key) {
                it.header.text = caption
                return
            }
        }
        val old = window
        val draft = old?.takeIf { it.request == selected }?.input?.text?.toString().orEmpty()
        try {
            val panel = OverlayPanel(context, key, current.active.request, expanded, editing, x, y)
            panel.header.text = caption
            panel.drag { dx, dy ->
                val metrics = panel.root.resources.displayMetrics
                x = (x + dx).coerceIn(0, (metrics.widthPixels - panel.root.width).coerceAtLeast(0))
                y = (y + dy).coerceIn(0, (metrics.heightPixels - panel.root.height).coerceAtLeast(0))
                panel.params.x = x
                panel.params.y = y
                try { wm.updateViewLayout(panel.root, panel.params) }
                catch (_: RuntimeException) { remove() }
            }
            panel.header.setOnClickListener {
                if (!editing) { expanded = !expanded; render() }
            }
            if (expanded) {
                panel.line(current.active.title)
                if (editing) {
                    panel.line(if (current.finished) "发给当前会话" else "本次成功后发送，停止或失败时暂停追问")
                    val field = panel.editor(draft)
                    panel.actions {
                        action("取消") { editing = false; render() }
                        action("发送") {
                            val text = field.text.toString().trim()
                            if (text.isEmpty() || sending) return@action
                            sending = true
                            field.isEnabled = false
                            scope.launch {
                                try {
                                    val options = app.prefs.values.first()
                                    if (!available() || window !== panel) return@launch
                                    engine.quickReply(id, current, options, text)
                                    completed.remove(id, current)
                                    if (selected == current.active.request) editing = false
                                    app.report(if (id in engine.playing.value) "已加入追问队列" else "追问已发送")
                                } catch (e: Exception) {
                                    app.report(e.explain())
                                } finally {
                                    sending = false
                                    field.isEnabled = true
                                    render()
                                }
                            }
                        }
                    }
                } else {
                    panel.actions {
                        action(attention ?: "返回对话") {
                            try {
                                app.startActivity(Intent(app, MainActivity::class.java).putExtra("chat", id)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                            } catch (_: RuntimeException) { app.report("请手动返回 NyxChat") }
                        }
                        if (current.reply != null && attention == null) action("追问") { editing = true; render() }
                        if (!current.finished) action("停止") { engine.stop(id, current.active.request) }
                    }
                    panel.actions {
                        if (tasks.size > 1) action("切换 · ${tasks.keys.indexOf(id)+1}/${tasks.size}") {
                            selected = tasks.values.elementAt((tasks.keys.indexOf(id) + 1) % tasks.size).active.request
                            render()
                        }
                        action("收起") { expanded = false; render() }
                        action("隐藏") {
                            hidden.add(current.active.request)
                            completed.remove(id)
                            render()
                        }
                    }
                }
            }
            old?.let { wm.removeViewImmediate(it.root) }
            window = panel
            wm.addView(panel.root, panel.params)
            panel.input?.let { field ->
                field.requestFocus()
                field.post { if (field.isAttachedToWindow)
                    app.getSystemService(InputMethodManager::class.java).showSoftInput(field, 0) }
            }
        } catch (_: RuntimeException) {
            remove()
            settings.overlay(false)
            app.report("悬浮窗不可用，已关闭。请检查系统授权")
        }
    }
}

private class OverlayPanel(
    app: Context, val key: List<Any?>, val request: String, expanded: Boolean, editing: Boolean, x: Int, y: Int,
) {
    private val isDark = (app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private val context = ContextThemeWrapper(
        app,
        if (isDark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar,
    )
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    val params = LayoutParams(
        if (expanded) dp(312).coerceAtMost(context.resources.displayMetrics.widthPixels) else LayoutParams.WRAP_CONTENT,
        LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_APPLICATION_OVERLAY,
        LayoutParams.FLAG_SECURE or LayoutParams.FLAG_NOT_TOUCH_MODAL or (if (editing) 0 else LayoutParams.FLAG_NOT_FOCUSABLE),
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        this.x = x
        this.y = y
        softInputMode = LayoutParams.SOFT_INPUT_ADJUST_PAN
        title = "NyxChat"
    }
    val root = LinearLayout(context).apply {
        filterTouchesWhenObscured = true
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), 0, dp(14), if (expanded) dp(10) else 0)
        elevation = dp(6).toFloat()
        background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            if (isDark) {
                setColor(Color.argb(235, 34, 31, 48))
                setStroke(dp(1), Color.argb(140, 205, 179, 255))
            } else {
                setColor(Color.argb(240, 250, 248, 255))
                setStroke(dp(1), Color.rgb(205, 179, 255))
            }
        }
    }
    val header = TextView(context).apply {
        setTextColor(if (isDark) Color.rgb(205, 179, 255) else Color.rgb(46, 26, 89))
        typeface = Typeface.DEFAULT_BOLD
        textSize = 13.5f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = dp(268)
        minHeight = dp(48)
        gravity = Gravity.CENTER_VERTICAL
        root.addView(this)
    }
    var input: EditText? = null
    fun editor(draft: String) = EditText(context).apply {
        hint = "输入文字追问"
        setTextColor(if (isDark) Color.rgb(238, 234, 248) else Color.rgb(30, 26, 43))
        setHintTextColor(if (isDark) Color.rgb(160, 150, 184) else Color.rgb(122, 112, 145))
        filters = arrayOf(InputFilter.LengthFilter(20000))
        maxLines = 3
        setText(draft)
        setSelection(length())
        input = this
        root.addView(this)
    }
    fun line(value: String) = TextView(context).apply {
        setTextColor(if (isDark) Color.rgb(238, 234, 248) else Color.rgb(74, 65, 96))
        textSize = 13.5f
        text = value
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, dp(2), 0, dp(4))
        root.addView(this)
    }
    fun actions(block: OverlayPanel.() -> Unit) {
        row = LinearLayout(context).apply {
            setPadding(0, dp(4), 0, 0)
        }
        root.addView(row)
        block()
    }
    private lateinit var row: LinearLayout
    fun action(name: String, click: () -> Unit) {
        val isStop = name == "停止"
        val bg = when {
            isStop && isDark -> Color.rgb(71, 33, 40)
            isStop -> Color.rgb(255, 234, 234)
            isDark -> Color.rgb(61, 49, 92)
            else -> Color.rgb(236, 226, 255)
        }
        val fg = when {
            isStop && isDark -> Color.rgb(255, 156, 164)
            isStop -> Color.rgb(198, 61, 74)
            isDark -> Color.rgb(245, 239, 255)
            else -> Color.rgb(53, 32, 97)
        }
        row.addView(TextView(context).apply {
            text = name
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setTextColor(fg)
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(bg)
            }
            setOnClickListener { click() }
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(dp(3), dp(3), dp(3), dp(3))
        })
    }
    @Suppress("ClickableViewAccessibility")
    fun drag(move: (Int, Int) -> Unit) {
        var x = 0f
        var y = 0f
        var dragging = false
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        header.setOnTouchListener { view, event ->
            val dx = event.rawX - x
            val dy = event.rawY - y
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x = event.rawX; y = event.rawY; dragging = false }
                MotionEvent.ACTION_MOVE -> if (dragging || abs(dx) + abs(dy) > slop) {
                    dragging = true
                    move(dx.toInt(), dy.toInt())
                    x = event.rawX
                    y = event.rawY
                }
                MotionEvent.ACTION_UP -> if (!dragging) view.performClick()
            }
            true
        }
    }
}
