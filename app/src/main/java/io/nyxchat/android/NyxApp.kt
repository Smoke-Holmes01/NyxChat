package io.nyxchat.android

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class NyxApp : Application() {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val prefs by lazy { PreferencesStore(this, db.store()) }
    internal val terminal by lazy { TerminalClient(this) }
    val pictures by lazy { Pictures(this) }
    val api by lazy { OpenAI(pictures::file) { prefs.values.first() }.also {
        it.accounts = ChatGptAccounts(this, db, it)
        it.nyx = NyxAi(this, it)
    } }
    internal val nyxAi get() = checkNotNull(api.nyx)
    internal val chatGpt get() = checkNotNull(api.accounts)
    val db by lazy { openNyxDatabase(this, "nyx.db") }
    internal val mcpAccounts get() = engine.mcpAccounts
    internal val mcpSignIn by lazy { McpSignIn(mcpAccounts, api, main, ::report, engine.serial) }
    val engine by lazy { Engine(db, api, pictures, ::report, ::completed, this) }
    private val notifications get() = getSystemService(NotificationManager::class.java)
    internal val taskSettings by lazy { TaskSettings(this) }
    internal val overlay by lazy { TaskOverlay(this, main) }
    private var visible = false
    private var background = false
    private var notifyOnFinish = false
    internal val serviceRequested = MutableStateFlow(false)
    private var retirement: Job? = null
    private var rejected = false
    private val editing = Mutex()

    private val staging by lazy { java.io.File(noBackupFilesDir, "restore") }
    internal val draftFiles by lazy { Pictures(this, java.io.File(noBackupFilesDir, "draft-import")) }
    internal val backup by lazy { Backup(this, db, pictures, staging) }
    internal val modelsDev by lazy { ModelsDevUpdater(this, api) }
    internal val updater by lazy { AppUpdater(this, api, ::report) }

    internal suspend fun <T> storageAction(block: (Options) -> T): T = editing.withLock {
        val options = prefs.values.first()
        engine.whileIdle { block(options) }
    }

    override fun onCreate() {
        super.onCreate()
        if (java.io.File("/proc/self/cmdline").readText().substringBefore('\u0000').endsWith(":linux")) return
        LocalScript.install(this)
        overlay.observe()
        for (folder in listOf("work-share", "camera")) {
            java.io.File(cacheDir, folder).listFiles()?.filter {
                it.isFile && it.lastModified() < System.currentTimeMillis() - 86_400_000L
            }?.forEach { it.delete() }
        }
        updater.sweepTempFiles()
        main.launch(Dispatchers.IO) { modelsDev.start() }
        draftFiles.sweep(emptyList())
        staging.mkdirs()
        staging.listFiles()?.forEach { it.delete() }
        notifications.createNotificationChannel(NotificationChannel("generation", "生成状态", NotificationManager.IMPORTANCE_LOW))
        notifications.createNotificationChannel(NotificationChannel("done", "回复完成", NotificationManager.IMPORTANCE_DEFAULT))
        ContextCompat.registerReceiver(this, object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                visibility(false)
                engine.phone.revoke()
                overlay.screenOff()
            }
        }, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        engine.run { engine.dao.record(Usage(uid(), "", "", "launch", null)) }
        main.launch {
            combine(prefs.values, engine.active) { settings, tasks -> settings to tasks }.collect { (o, tasks) ->
                notifyOnFinish = o.notify
                if (!o.background || tasks.isEmpty()) rejected = false
                background = o.background && !rejected
                enforce()
                val intent = Intent(this@NyxApp, GenerationService::class.java)
                if (background && tasks.isNotEmpty()) {
                    retirement?.cancel()
                    retirement = null
                    if (serviceRequested.value) return@collect
                    try {
                        startForegroundService(intent)
                        serviceRequested.value = true
                    } catch (_: RuntimeException) { denied() }
                } else if (serviceRequested.value && retirement == null) {
                    // Share one service across bursts. Keep the foreground notification
                    // posted long enough for Android to deliver it before removal.
                    retirement = main.launch {
                        delay(650)
                        serviceRequested.value = false
                        retirement = null
                    }
                }
            }
        }
    }

    fun denied() {
        retirement?.cancel()
        retirement = null
        serviceRequested.value = false
        rejected = true
        background = false
        report("系统限制后台服务，离开应用将停止生成")
        enforce()
    }

    fun visibility(value: Boolean) {
        visible = value
        enforce()
    }

    private fun enforce() {
        overlay.enabled.value = !visible && background
        engine.allowed = visible || background
        if (!engine.allowed) engine.stopAll()
    }

    fun disconnectChatGpt(id: String, delete: Boolean = false) {
        main.launch {
            try {
                if (!chatGpt.signOut(id)) report("已在本机退出，远端撤销未确认，请在 ChatGPT 设置中断开连接")
                else report("已退出 ChatGPT")
                if (delete) engine.deleteProvider(id)
            } catch (e: Exception) { report(e.explain()) }
        }
    }

    fun report(text: String) {
        main.launch { Toast.makeText(this@NyxApp, text, Toast.LENGTH_LONG).show() }
    }

    suspend fun saveWeb(settings: WebConfig) = editing.withLock {
        settings.validate()
        prefs.save(prefs.values.first().copy(web = kotlinx.serialization.json.Json.encodeToString(settings)))
    }

    fun edit(transform: (Options) -> Options) {
        main.launch {
            try { editing.withLock { prefs.save(transform(prefs.values.first())) } }
            catch (e: Exception) { report(e.explain()) }
        }
    }

    fun openIntent(id: String) = PendingIntent.getActivity(this, id.hashCode(),
        Intent(this, MainActivity::class.java).putExtra("chat", id).setAction("open.$id"),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun completed(id: String) {
        main.launch {
            if (notifyOnFinish && !visible &&
                (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)) {
                notifications.notify("done.$id", 2, NotificationCompat.Builder(this@NyxApp, "done")
                    .setSmallIcon(R.drawable.ic_status).setContentTitle("NyxChat · 回复完成")
                    .setAutoCancel(true).setContentIntent(openIntent(id)).build())
            }
        }
    }
}

class GenerationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as NyxApp
    private val manager get() = getSystemService(NotificationManager::class.java)
    private var shown = emptyMap<String, TaskProgress>()
    private var requestedPromotion = false

    override fun onBind(intent: Intent?) = null

    private var subscription: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A fast response may finish before Android delivers this start. Promote first,
        // then retire only this startId so a later request cannot be stopped with it.
        subscription?.cancel()
        intent?.getStringExtra("chat")?.let { app.engine.stop(it, intent.getStringExtra("request")) }
        var headerCount = app.engine.active.value.size
        try {
            startForeground(1, header(headerCount))
        } catch (_: RuntimeException) {
            app.denied()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        subscription = scope.launch {
            combine(app.engine.progress, app.taskSettings.promoted, app.serviceRequested) { _, _, _ -> Unit }
                .conflate().collect {
                // Collapse rapid phase changes and skip short-lived cards. Android drops
                // notification updates when the app exceeds its enqueue quota.
                if (app.serviceRequested.value) delay(350)
                if (!app.serviceRequested.value) {
                    stopSelfResult(startId)
                    return@collect
                }
                val tasks = app.engine.progress.value
                val promote = app.taskSettings.promoted.value
                val previous = shown
                val wasEnabled = requestedPromotion
                requestedPromotion = promote
                (previous.keys - tasks.keys).forEach { manager.cancel(it, 3) }
                shown = tasks
                if (tasks.isEmpty()) {
                    if (headerCount != 0) manager.notify(1, header(-1))
                    headerCount = 0
                    return@collect
                }
                if (headerCount != tasks.size) {
                    headerCount = tasks.size
                    manager.notify(1, header(headerCount))
                }
                for ((id, state) in tasks) {
                    val wasRequested = wasEnabled && previous[id]?.attention != null
                    val request = promote && state.attention != null
                    if (previous[id] == state && wasRequested == request) continue
                    val task = state.active
                    val stop = PendingIntent.getService(this@GenerationService, id.hashCode(),
                        Intent(this@GenerationService, GenerationService::class.java)
                            .setAction("stop." + task.request).putExtra("chat", id).putExtra("request", task.request),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    val notification = NotificationCompat.Builder(this@GenerationService, "generation")
                        .setContentTitle(task.label)
                        .setContentText(listOf(state.details, task.title).filter(String::isNotEmpty).joinToString(" · "))
                        .setWhen(state.since).setUsesChronometer(true)
                        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                        .apply {
                            if (state.attention == null) setProgress(0, 0, true)
                            else if (promote && Build.VERSION.SDK_INT >= 36) {
                                setRequestPromotedOngoing(true)
                                setShortCriticalText(state.attention)
                            }
                        }
                        .setSmallIcon(R.drawable.ic_status).setOngoing(true).setOnlyAlertOnce(true)
                        .addAction(0, "停止", stop).setContentIntent(app.openIntent(id)).build()
                    manager.notify(id, 3, notification)
                    if (Build.VERSION.SDK_INT >= 36 && wasRequested && !request) {
                        verifyDemotion(id, state, notification)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    // Android can silently drop a notify() update in a burst. If a previous
    // promotion request is still posted, retry only this downgrade. Never
    // recreate a dismissed card or replace the status of a newer turn.
    private fun verifyDemotion(id: String, state: TaskProgress, ordinary: Notification) {
        scope.launch {
            for (pause in listOf(1200L, 2400L)) {
                delay(pause)
                if (!app.serviceRequested.value || shown[id] != state || app.engine.progress.value[id] != state ||
                    (state.attention != null && app.taskSettings.promoted.value)) return@launch
                val card = manager.activeNotifications.firstOrNull { it.id == 3 && it.tag == id } ?: return@launch
                if (!NotificationCompat.isRequestPromotedOngoing(card.notification)) return@launch
                manager.notify(id, 3, ordinary)
            }
        }
    }

    private fun header(size: Int) = NotificationCompat.Builder(this, "generation")
        .setSmallIcon(R.drawable.ic_status).setContentTitle("NyxChat")
        .setContentText(when (size) { -1 -> "正在结束任务"
            0 -> "连接中"
            else -> "正在处理 $size 个会话" })
        .setOngoing(true).setOnlyAlertOnce(true).build()

    override fun onTimeout(startId: Int, fgsType: Int) {
        app.denied()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        shown.keys.forEach { manager.cancel(it, 3) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}


