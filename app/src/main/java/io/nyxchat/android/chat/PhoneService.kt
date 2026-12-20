package io.nyxchat.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.*
import android.os.Build
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.widget.*
import androidx.annotation.RequiresApi
import androidx.core.graphics.scale
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream

class PhoneService : AccessibilityService() {
    private val control get() = (application as NyxApp).engine.phone
    private val gateway: PhoneGateway = object : PhoneGateway {
        override suspend fun confirm(permit: PhonePermit, command: PhoneCommand, model: String,
            current: () -> Boolean): PhoneResult = withContext(Dispatchers.Main.immediate) {
            if (!current() || control.connection.value?.gateway !== this@PhoneService.gateway) throw Problem("设备授权已失效")
            withTimeoutOrNull(120000) { prompt(permit, command, model, current) }
                ?: throw Problem("设备确认已超时")
        }
    }

    override fun onServiceConnected() { control.connect(gateway) }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() { control.interrupt(gateway) }
    override fun onUnbind(intent: Intent?): Boolean {
        control.disconnect(gateway)
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        control.disconnect(gateway)
        super.onDestroy()
    }

    private suspend fun prompt(permit: PhonePermit, command: PhoneCommand, model: String,
        current: () -> Boolean): PhoneResult = coroutineScope {
        checkUnlocked()
        val wm = getSystemService(WindowManager::class.java)
        val dm = resources.displayMetrics
        fun dp(value: Int) = (value * dm.density).toInt()
        val box = LinearLayout(this@PhoneService).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(Color.rgb(36, 32, 51))
            filterTouchesWhenObscured = true
        }
        val params = LayoutParams(minOf(dp(400), dm.widthPixels - dp(16)), LayoutParams.WRAP_CONTENT,
            LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        fun label(value: String, size: Float = 14f) = TextView(this@PhoneService).apply {
            text = value
            setTextColor(Color.WHITE)
            textSize = size
        }
        val tool = command.tool
        val outcome = CompletableDeferred<PhoneResult>()
        var preview: PhoneResult? = null
        var picture: Bitmap? = null
        val node = command.node?.let { permit.tree?.rows?.getOrNull(it - 1) }
        val instructions = when {
            tool == PhoneTool.OPEN -> "只启动下方应用，不读取内容。"
            tool == PhoneTool.NOTIFICATIONS -> "先切换到下方应用。只展开通知栏，模型看不到通知。"
            else -> "请手动切到下方应用，核对页面再继续。请勿在敏感页面操作。"
        }
        val heading = LinearLayout(this@PhoneService)
        heading.gravity = Gravity.CENTER_VERTICAL
        heading.addView(label("NyxChat  ·  ${command.summary}", 16f),
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val move = Button(this@PhoneService).apply {
            text = "移到底部"
            filterTouchesWhenObscured = true
            setOnClickListener {
                val atTop = params.gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.TOP
                params.gravity = Gravity.CENTER_HORIZONTAL or if (atTop) Gravity.BOTTOM else Gravity.TOP
                text = if (atTop) "移到顶部" else "移到底部"
                wm.updateViewLayout(box, params)
            }
        }
        heading.addView(move)
        box.addView(heading)
        val status = label(instructions)
        val details = LinearLayout(this@PhoneService).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this@PhoneService).apply { addView(details) }
        fun render() {
            details.removeAllViews()
            details.addView(status)
            details.addView(label("${permit.app.label} · ${permit.app.pkg}\n模型 · $model"))
            if (node != null) details.addView(label("目标 · ${node.label.ifBlank { node.kind }}"))
            command.text?.let { details.addView(label("替换内容\n$it")) }
            picture?.let { image ->
                details.addView(ImageView(this@PhoneService).apply {
                    setImageBitmap(image)
                    adjustViewBounds = true
                    contentDescription = "待发送的窗口截图"
                }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            if (preview != null && picture == null) details.addView(label(preview!!.message))
        }
        render()
        box.addView(scroll, ViewGroup.LayoutParams.MATCH_PARENT, minOf(dp(160), dm.heightPixels / 3))
        val actions = LinearLayout(this@PhoneService)
        box.addView(actions)
        fun button(title: String, click: () -> Unit): Button = Button(this@PhoneService).apply {
            text = title
            filterTouchesWhenObscured = true
            setOnClickListener { click() }
            actions.addView(this, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        button("结束") { control.revoke(permit) }
        button("拒绝") { outcome.complete(PhoneResult("用户取消了本次操作", declined = true)) }
        val inspect = tool == PhoneTool.READ || tool == PhoneTool.CAPTURE
        val accept = button(if (inspect) "预览" else "执行一次") {}
        fun check() {
            if (!current() || outcome.isCompleted) throw Problem("操作授权已失效")
            checkUnlocked()
        }
        accept.setOnClickListener {
            accept.isEnabled = false
            launch {
                try {
                    check()
                    if (preview != null) {
                        phoneWindow(permit.app, inspect = false)
                        outcome.complete(preview!!)
                        return@launch
                    }
                    if (tool == PhoneTool.OPEN) {
                        if (permit.app !in withContext(Dispatchers.IO) { phoneApps() }) throw Problem("应用已变更")
                        check()
                        startActivity(Intent.makeMainActivity(permit.app.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        outcome.complete(PhoneResult("已请求系统打开用户选定的应用"))
                        return@launch
                    }
                    val frame = phoneWindow(permit.app, inspect || tool.requiresTree || tool == PhoneTool.SWIPE)
                    check()
                    when (tool) {
                        PhoneTool.READ -> {
                            val text = frame.tree.describe()
                            if (text.isBlank()) throw Problem("没有可读取的控件")
                            preview = PhoneResult(text, tree = frame.tree)
                        }
                        PhoneTool.CAPTURE -> {
                            if (Build.VERSION.SDK_INT < 34) throw Problem("单窗口截图需要 Android 14")
                            val bitmap = capture(frame.windowId)
                            picture = bitmap
                            val bytes = withContext(Dispatchers.Default) {
                                ByteArrayOutputStream().use {
                                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 86, it)) throw Problem("截图编码失败")
                                    it.toByteArray()
                                }
                            }
                            if (bytes.size > 1500000) throw Problem("截图过大")
                            preview = PhoneResult("已分享当前窗口截图", jpeg = bytes)
                        }
                        else -> {
                            val ok = when (tool) {
                                PhoneTool.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
                                PhoneTool.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
                                PhoneTool.NOTIFICATIONS -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                                PhoneTool.SWIPE -> {
                                    val position = IntArray(2).also(box::getLocationOnScreen)
                                    val area = Rect(frame.bounds)
                                    if (params.gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.TOP)
                                        area.top = maxOf(area.top, position[1] + box.height)
                                    else area.bottom = minOf(area.bottom, position[1])
                                    swipe(area, command.direction!!)
                                }
                                else -> frame.act(command, permit.tree)
                            }
                            outcome.complete(PhoneResult(if (ok) "系统已接受本次操作，请核对实际结果" else "系统未执行本次操作"))
                            return@launch
                        }
                    }
                    check()
                    render()
                    scroll.layoutParams = scroll.layoutParams.apply { height = minOf(dm.heightPixels * 45 / 100, (dm.heightPixels - dp(220)).coerceAtLeast(dp(70))) }
                    status.text = "请核对下方内容。发送后模型可能在回复中复述。"
                    accept.text = "发送一次"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    outcome.completeExceptionally(if (e is Problem) e else Problem("设备操作未完成"))
                } finally { accept.isEnabled = true }
            }
        }
        wm.addView(box, params)
        try { outcome.await() } finally {
            try { wm.removeViewImmediate(box) } catch (_: IllegalArgumentException) { /* Service detached. */ }
            picture = null
            preview = null
        }
    }

    private suspend fun swipe(rect: Rect, direction: String): Boolean {
        if (windows.any { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD })
            throw Problem("请先收起键盘再滑动")
        val top = rect.top
        val height = rect.bottom - top
        if (height < 160 || rect.width() < 160) throw Problem("可用滑动区域过小")
        val x = rect.exactCenterX()
        val y = top + height / 2f
        val dx = rect.width() * when (direction) { "left" -> -.22f; "right" -> .22f; else -> 0f }
        val dy = height * when (direction) { "up" -> -.22f; "down" -> .22f; else -> 0f }
        val path = Path().apply { moveTo(x - dx, y - dy); lineTo(x + dx, y + dy) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 350)).build()
        val done = CompletableDeferred<Boolean>()
        if (!dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { done.complete(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { done.complete(false) }
        }, null)) return false
        return withTimeoutOrNull(2000) { done.await() } == true
    }

    @RequiresApi(34)
    private suspend fun capture(id: Int): Bitmap {
        val result = CompletableDeferred<Bitmap>()
        takeScreenshotOfWindow(id, mainExecutor, object : TakeScreenshotCallback {
            override fun onFailure(errorCode: Int) {
                result.completeExceptionally(Problem("无法截取此窗口，可能受到系统保护"))
            }
            override fun onSuccess(screenshot: ScreenshotResult) {
                try {
                    screenshot.hardwareBuffer.use { buffer ->
                        val raw = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace) ?: throw Problem("截图不可用")
                        val ratio = minOf(1f, 1400f / maxOf(raw.width, raw.height))
                        val scaled = raw.scale((raw.width * ratio).toInt().coerceAtLeast(1),
                            (raw.height * ratio).toInt().coerceAtLeast(1), true)
                        result.complete(scaled.copy(Bitmap.Config.ARGB_8888, false))
                    }
                } catch (_: Exception) { result.completeExceptionally(Problem("截图不可用")) }
            }
        })
        return withTimeoutOrNull(4500) { result.await() } ?: throw Problem("截图超时")
    }
}
