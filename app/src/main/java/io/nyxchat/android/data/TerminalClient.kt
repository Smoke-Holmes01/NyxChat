package io.nyxchat.android

import android.content.*
import android.os.*
import kotlinx.coroutines.*
import java.security.MessageDigest

private val escapes = Regex("""\u001B(?:\[[0-?]*[ -/]*[@-~]|\][^\u0007]*\u0007|.)""")
internal fun String.transcript(): String {
    // The service retains a sliding UTF-16 window and may split a surrogate pair.
    return trimStart { it.isLowSurrogate() }.trimEnd { it.isHighSurrogate() }
        .replace(escapes, "").replace("\r\n", "\n").replace('\r', '\n')
        .filter { it == '\n' || it == '\t' || it.code >= 32 && it.code != 127 }
}

internal fun String.terminalToolLog(): String {
    val text = transcript()
    if (text.length <= 7000 && length < 32000) return text
    val tail = text.takeLast(7000).trimStart { it.isLowSurrogate() }
    return "【仅显示最近的终端日志】\n$tail"
}

internal fun FileAccess.terminalScope(chat: String): String {
    val raw = listOf(area.id, grant.owner, grant.epoch.substringBefore(':'), chat, directory?.epoch.orEmpty()).joinToString("") { "${it.length}:$it" }
    return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
}

internal class TerminalClient(private val app: NyxApp) {
    private var next = 0
    private var connecting = CompletableDeferred<Messenger>()
    private var bound = false
    private val waiting = mutableMapOf<Int, CompletableDeferred<Bundle>>()
    private val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
        waiting.remove(message.what)?.complete(message.data)
        true
    })
    fun available() = android.os.Build.SUPPORTED_64_BIT_ABIS.any { it == "arm64-v8a" || it == "x86_64" }


    private var connection: ServiceConnection? = null
    private fun disconnect() {
        val old = connection ?: return
        connection = null
        if (bound) app.unbindService(old)
        bound = false
        connecting.completeExceptionally(Problem("终端连接已断开，请刷新"))
        connecting = CompletableDeferred()
        val pending = waiting.values.toList()
        waiting.clear()
        pending.forEach { it.completeExceptionally(Problem("终端连接已断开，请刷新")) }
    }

    private fun newConnection() = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (connection === this) connecting.complete(Messenger(binder))
        }
        override fun onServiceDisconnected(name: ComponentName) {
            if (connection === this) disconnect()
        }
        override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
        override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
    }

    suspend fun call(op: String = "status", id: String = "", scope: String? = null,
                     text: String? = null, validate: suspend () -> Unit = {}): Bundle = withContext(Dispatchers.Main.immediate) {
        if (!available()) throw Problem("终端需要 ARM64 或 x86_64 设备")
        if (!bound) {
            val intent = Intent(app, io.nyxchat.terminal.TerminalService::class.java)
            val nextConnection = newConnection()
            bound = try {
                app.bindService(intent, nextConnection, Context.BIND_AUTO_CREATE)
            } catch (_: SecurityException) {
                throw Problem("系统拒绝启动终端服务")
            }
            if (bound) connection = nextConnection
            if (!bound) throw Problem("未能连接终端服务")
        }
        val attempt = connecting
        val service = withTimeoutOrNull(8000) { attempt.await() } ?: run {
            if (connecting === attempt) disconnect()
            throw Problem("连接超时，请唤醒终端后重试")
        }
        validate()
        ensureActive()
        val serial = ++next
        val result = CompletableDeferred<Bundle>()
        waiting[serial] = result
        try {
            service.send(android.os.Message.obtain().apply {
                what = serial
                replyTo = reply
                data = Bundle().apply {
                    putString("op", op)
                    putString("id", id)
                    putString("scope", scope)
                    putString("text", text)
                }
            })
            val response = withTimeoutOrNull(if (op == "install") 600_000L else if (op == "spawn") 60_000L else 10_000L) { result.await() } ?: throw Problem("终端响应超时，请先查看已有任务再决定是否重试")
            response.getString("error")?.let { throw Problem(it) }
            response
        } finally { waiting.remove(serial) }
    }

    suspend fun tool(tool: FileTool, access: FileAccess, chat: String, call: Invocation, validate: suspend () -> Unit): String {
        val scope = access.terminalScope(chat)
        val task = call.args.string("task").orEmpty()
        if (tool != FileTool.RUN && task.isBlank()) throw Problem("请提供任务 ID")
        val result = when (tool) {
            FileTool.RUN -> {
                val command = call.args.string("command")?.takeIf { it.isNotBlank() } ?: throw Problem("请输入命令")
                val started = call("spawn", scope = scope, text = command, validate = validate)
                delay(250)
                call("status", started.getString("id")!!, scope, validate = validate)
            }
            FileTool.LOG -> call("status", task, scope, validate = validate)
            FileTool.STOP -> call("stop", task, scope, validate = validate)
            else -> throw Problem("未知的命令工具")
        }
        val status = when {
            result.containsKey("exit") -> "已退出，退出码 ${result.getInt("exit")}"
            result.getBoolean("stopped") -> "正在停止"
            else -> "后台运行中"
        }
        return "任务 ${result.getString("id")} · $status\n" + result.getString("log").orEmpty().terminalToolLog()
    }
}
