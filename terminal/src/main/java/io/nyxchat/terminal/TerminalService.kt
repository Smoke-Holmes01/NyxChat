package io.nyxchat.terminal

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.*
import java.util.UUID

class TerminalService : Service() {
    private val linux by lazy { Linux(this) }
    private val worker = HandlerThread("NyxLinux")
    private lateinit var remote: Messenger
    private lateinit var handler: Handler
    private data class Session(val scope: String, val job: Job, val title: String, val command: String?)
    private val tabs = linkedMapOf<String, Session>()
    private var serial = 0

    override fun onCreate() {
        super.onCreate()
        worker.start()
        handler = Handler(worker.looper) { message ->
            val uid = message.sendingUid
            if (packageManager.checkSignatures(android.os.Process.myUid(), uid) != PackageManager.SIGNATURE_MATCH ||
                packageManager.getPackagesForUid(uid)?.contains("io.nyxchat.android") != true) return@Handler true
            val response = try { handle(message.data) }
            catch (e: Exception) { Bundle().apply { putString("error", e.message ?: "终端操作失败") } }
            catch (_: LinkageError) { Bundle().apply { putString("error", "该设备架构无法加载终端") } }
            try {
                message.replyTo?.send(Message.obtain().apply {
                    what = message.what
                    data = response
                })
            } catch (_: RemoteException) { /* caller has gone away */ }
            true
        }
        remote = Messenger(handler)
    }
    override fun onBind(intent: Intent) = remote.binder
    override fun onDestroy() {
        handler.post {
            tabs.values.forEach { it.job.stop() }
            worker.quitSafely()
        }
        super.onDestroy()
    }

    private fun handle(request: Bundle) = Bundle().apply {
        val op = request.getString("op")
        val scope = request.getString("scope")
        var id = request.getString("id").orEmpty()
        fun find(): Session = tabs[id]?.takeIf { scope == null || it.scope == scope }
            ?: error("该任务已关闭或不属于本会话")
        when (op) {
            "install" -> linux.install()
            "spawn" -> {
                check(tabs.size < 20) { "已有 20 个标签，请先关闭不用的标签" }
                check(tabs.values.count { it.job.exit == null } < 6) { "最多同时运行 6 个终端" }
                val command = request.getString("text")
                check(command == null || scope != null && scope != "manual")
                val group = scope ?: "manual"
                id = UUID.randomUUID().toString()
                val title = (if (command == null) "终端 " else "任务 ") + (++serial)
                val job = linux.spawn(group, command)
                tabs[id] = Session(group, job, title, command)
                if (command != null) handler.postDelayed({ if (job.exit == null) job.stop() }, 15 * 60_000L)
            }
            "input" -> {
                val session = find()
                check(session.command == null) { "后台任务不接受输入" }
                session.job.input(request.getString("text").orEmpty())
            }
            "stop" -> find().job.stop()
            "close" -> { find().job.stop(); tabs.remove(id); id = "" }
            "status" -> Unit
            else -> error("未知的终端请求")
        }
        putBoolean("ready", linux.ready())
        val visible = tabs.filterValues { scope == null || it.scope == scope }
        putStringArrayList("ids", ArrayList(visible.keys))
        putStringArrayList("names", ArrayList(visible.values.map {
            it.title + if (it.job.exit == null) " · 运行中" else " · ${it.job.exit}"
        }))
        if (id.isEmpty() && scope == null) id = visible.keys.lastOrNull().orEmpty()
        putString("id", id)
        if (id.isNotEmpty()) {
            val session = find()
            putString("scope", session.scope)
            putString("command", session.command)
            putBoolean("stopped", session.job.stopped)
            session.job.exit?.let { putInt("exit", it) }
            putString("log", session.job.text())
        }
    }
}
