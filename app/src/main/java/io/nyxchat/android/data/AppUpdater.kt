package io.nyxchat.android

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

internal interface UpdatePrefs {
    var ignoredVersionCode: Int
}

internal class SharedUpdatePrefs(private val prefs: SharedPreferences) : UpdatePrefs {
    override var ignoredVersionCode: Int
        get() = prefs.getInt(KEY_IGNORED_VERSION, 0)
        set(value) {
            prefs.edit().putInt(KEY_IGNORED_VERSION, value).apply()
        }

    companion object {
        private const val KEY_IGNORED_VERSION = "ignored_version_code"
    }
}

internal class MemoryUpdatePrefs(override var ignoredVersionCode: Int = 0) : UpdatePrefs

@Serializable
data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val publishedAt: String = "",
    val apkUrl: String,
    val pageUrl: String = AppUpdater.DEFAULT_PAGE_URL,
    val sha256: String,
    val apkSize: Long = 0L,
    val forceUpdate: Boolean = false,
    val changelog: String = "",
) {
    fun validate() {
        if (versionCode <= 0) throw Problem("更新清单版本号无效")
        if (versionName.isBlank() || versionName.length > 64) throw Problem("更新清单版本名称无效")
        val apkHttp = apkUrl.trim().toHttpUrlOrNull() ?: throw Problem("更新包地址无效")
        if (!apkHttp.isHttps) throw Problem("更新包必须使用 HTTPS 地址")
        if (pageUrl.isNotBlank()) {
            val pageHttp = pageUrl.trim().toHttpUrlOrNull() ?: throw Problem("更新页面地址无效")
            if (!pageHttp.isHttps) throw Problem("更新页面必须使用 HTTPS 地址")
        }
        val cleanSha = sha256.trim().lowercase(Locale.ROOT)
        if (!HEX_64.matches(cleanSha)) throw Problem("更新清单缺少有效的 SHA-256 校验值")
        if (apkSize < 0L || apkSize > AppUpdater.MAX_APK_BYTES) throw Problem("更新包体积超出限制")
    }

    companion object {
        private val HEX_64 = Regex("^[0-9a-f]{64}$")
    }
}

sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data class Checking(val manual: Boolean) : UpdateUiState
    data class Available(
        val manifest: UpdateManifest,
        val error: String? = null,
    ) : UpdateUiState
    data class Downloading(
        val manifest: UpdateManifest,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : UpdateUiState {
        val progress: Float?
            get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
    }
    data class ReadyToInstall(
        val manifest: UpdateManifest,
        val apkFile: File,
    ) : UpdateUiState
}

internal fun formatUpdateBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kib = 1024.0
    val mib = kib * 1024.0
    return when {
        bytes >= mib -> String.format(Locale.US, "%.1f MB", bytes / mib)
        bytes >= kib -> String.format(Locale.US, "%.0f KB", bytes / kib)
        else -> "$bytes B"
    }
}

internal fun detectInstrumentationTest(): Boolean = try {
    val clazz = Class.forName("androidx.test.platform.app.InstrumentationRegistry")
    clazz.getMethod("getInstrumentation").invoke(null) != null
} catch (_: Throwable) {
    false
}

private class HttpsRedirectSignal(val nextUrl: HttpUrl) : RuntimeException()

class AppUpdater internal constructor(
    private val api: OpenAI,
    private val cacheRoot: File,
    private val prefs: UpdatePrefs,
    internal val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    internal val currentVersionName: String = BuildConfig.VERSION_NAME,
    private val manifestUrl: String = DEFAULT_MANIFEST_URL,
    private val isInstrumentationTest: () -> Boolean = ::detectInstrumentationTest,
    private val report: (String) -> Unit = {},
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    internal constructor(context: Context, api: OpenAI, report: (String) -> Unit) : this(
        api = api,
        cacheRoot = File(context.cacheDir, "updates"),
        prefs = SharedUpdatePrefs(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)),
        report = report,
    )

    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    private val launchChecked = AtomicBoolean(false)
    private var checkJob: Job? = null
    private var downloadJob: Job? = null

    fun sweepTempFiles() {
        cacheRoot.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.endsWith(".part") ||
                    file.lastModified() < System.currentTimeMillis() - 86_400_000L)
            ) {
                file.delete()
            }
        }
    }

    fun checkOnLaunch() {
        if (isInstrumentationTest()) return
        if (!launchChecked.compareAndSet(false, true)) return
        checkJob?.cancel()
        checkJob = scope.launch {
            try {
                checkNow(manual = false)
            } catch (_: Throwable) {
            }
        }
    }

    fun checkManual() {
        if (_state.value is UpdateUiState.Downloading) return
        checkJob?.cancel()
        checkJob = scope.launch {
            checkNow(manual = true)
        }
    }

    internal suspend fun checkNow(manual: Boolean): UpdateManifest? {
        if (_state.value is UpdateUiState.Downloading) return null
        val previous = _state.value
        if (manual || previous is UpdateUiState.Idle) {
            _state.value = UpdateUiState.Checking(manual = manual)
        }
        return try {
            val manifest = fetchManifest()
            val hasNewer = manifest.versionCode > currentVersionCode
            val ignored = !manual && !manifest.forceUpdate && prefs.ignoredVersionCode == manifest.versionCode
            if (hasNewer && !ignored) {
                _state.value = UpdateUiState.Available(manifest)
                manifest
            } else {
                _state.value = UpdateUiState.Idle
                if (manual) {
                    report("当前已是最新版本（v$currentVersionName）")
                }
                null
            }
        } catch (e: CancellationException) {
            if (_state.value is UpdateUiState.Checking) _state.value = UpdateUiState.Idle
            throw e
        } catch (e: Throwable) {
            _state.value = UpdateUiState.Idle
            if (manual) {
                report("检查更新失败：${e.explain()}")
            }
            null
        }
    }

    internal suspend fun fetchManifest(): UpdateManifest {
        val target = manifestUrl.trim().toHttpUrlOrNull() ?: throw Problem("更新清单地址无效")
        if (!target.isHttps) throw Problem("更新清单必须使用 HTTPS 地址")
        val raw = performHttpsGet(target) { body ->
            val source = body.source()
            if (source.request(MAX_MANIFEST_BYTES + 1L)) {
                throw Problem("更新清单体积超出限制")
            }
            body.string()
        }
        val decoded = try {
            manifestJson.decodeFromString<UpdateManifest>(raw)
        } catch (_: Exception) {
            throw Problem("更新清单格式无法识别")
        }
        decoded.validate()
        return decoded
    }

    fun startDownload(manifest: UpdateManifest) {
        if (_state.value is UpdateUiState.Downloading) return
        downloadJob?.cancel()
        downloadJob = scope.launch {
            try {
                downloadAndVerify(manifest)
            } catch (_: Throwable) {
            }
        }
    }

    internal suspend fun downloadAndVerify(manifest: UpdateManifest): File {
        manifest.validate()
        return withContext(Dispatchers.IO) {
            cacheRoot.mkdirs()
            val target = File(cacheRoot, "NyxChat-${manifest.versionCode}.apk")
            val part = File(cacheRoot, "NyxChat-${manifest.versionCode}.apk.part")
            val expectedSha = manifest.sha256.trim().lowercase(Locale.ROOT)

            if (target.isFile && (manifest.apkSize <= 0L || target.length() == manifest.apkSize)) {
                val existingSha = runCatching { sha256Hex(target) }.getOrNull()
                if (existingSha == expectedSha) {
                    _state.value = UpdateUiState.ReadyToInstall(manifest, target)
                    return@withContext target
                }
                target.delete()
            }
            if (part.exists()) part.delete()

            val apkHttp = manifest.apkUrl.trim().toHttpUrlOrNull() ?: throw Problem("更新包地址无效")
            try {
                performHttpsGet(apkHttp) { body ->
                    val contentLen = body.contentLength()
                    val total = when {
                        contentLen > 0L -> contentLen
                        manifest.apkSize > 0L -> manifest.apkSize
                        else -> 0L
                    }
                    if (total > MAX_APK_BYTES) throw Problem("更新包体积超出限制")
                    _state.value = UpdateUiState.Downloading(manifest, 0L, total)

                    val digest = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(32 * 1024)
                    var downloaded = 0L
                    var lastEmittedBytes = 0L
                    var lastEmitAt = 0L

                    body.byteStream().use { input ->
                        FileOutputStream(part).use { output ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                downloaded += read
                                if (downloaded > MAX_APK_BYTES) {
                                    throw Problem("更新包体积超出限制")
                                }
                                digest.update(buffer, 0, read)
                                output.write(buffer, 0, read)

                                val now = System.currentTimeMillis()
                                if (downloaded - lastEmittedBytes >= 64 * 1024L || now - lastEmitAt >= 80L) {
                                    lastEmittedBytes = downloaded
                                    lastEmitAt = now
                                    _state.value = UpdateUiState.Downloading(manifest, downloaded, total)
                                }
                            }
                            output.flush()
                        }
                    }

                    if (manifest.apkSize > 0L && downloaded != manifest.apkSize) {
                        throw Problem("更新包下载不完整，请重试")
                    }
                    val actualSha = digest.digest().toHexLower()
                    if (actualSha != expectedSha) {
                        throw Problem("更新包 SHA-256 校验未通过，已丢弃文件")
                    }
                    _state.value = UpdateUiState.Downloading(manifest, downloaded, if (total > 0L) total else downloaded)
                }

                if (target.exists() && !target.delete()) {
                    throw Problem("无法覆盖旧更新包缓存")
                }
                if (!part.renameTo(target)) {
                    part.copyTo(target, overwrite = true)
                    part.delete()
                }
                _state.value = UpdateUiState.ReadyToInstall(manifest, target)
                target
            } catch (e: CancellationException) {
                part.delete()
                _state.value = UpdateUiState.Available(manifest)
                throw e
            } catch (e: Throwable) {
                part.delete()
                _state.value = UpdateUiState.Available(manifest, error = e.explain())
                throw e
            }
        }
    }

    fun cancelDownload() {
        val current = _state.value
        downloadJob?.cancel()
        downloadJob = null
        if (current is UpdateUiState.Downloading) {
            _state.value = UpdateUiState.Available(current.manifest)
        }
    }

    fun dismiss() {
        val current = _state.value
        val force = when (current) {
            is UpdateUiState.Available -> current.manifest.forceUpdate
            is UpdateUiState.ReadyToInstall -> current.manifest.forceUpdate
            is UpdateUiState.Downloading -> current.manifest.forceUpdate
            else -> false
        }
        if (force) return
        downloadJob?.cancel()
        downloadJob = null
        _state.value = UpdateUiState.Idle
    }

    fun ignoreVersion(versionCode: Int) {
        val current = _state.value
        if (current is UpdateUiState.Available && current.manifest.forceUpdate) return
        prefs.ignoredVersionCode = versionCode
        downloadJob?.cancel()
        downloadJob = null
        _state.value = UpdateUiState.Idle
    }

    fun installApk(context: Context, apkFile: File): Boolean {
        if (!apkFile.isFile) {
            report("安装包文件不存在，请重新下载")
            val current = _state.value
            if (current is UpdateUiState.ReadyToInstall) {
                _state.value = UpdateUiState.Available(current.manifest, error = "安装包缓存已清理，请重新下载")
            }
            return false
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(settingsIntent) }
                .onFailure { report("请在系统设置中允许 NyxChat 安装未知应用") }
            return false
        }
        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.capture", apkFile)
            val installIntent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(installIntent)
            true
        } catch (e: Exception) {
            report("无法拉起系统安装器：${e.localizedMessage ?: "请尝试浏览器下载"}")
            false
        }
    }

    fun openInBrowser(context: Context, url: String) {
        val parsed = url.trim().toHttpUrlOrNull()
        if (parsed == null || !parsed.isHttps) {
            report("下载链接无效")
            return
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(parsed.toString()))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure { report("未找到可打开链接的浏览器") }
    }

    private suspend fun <T> performHttpsGet(
        initialUrl: HttpUrl,
        consume: suspend (ResponseBody) -> T,
    ): T {
        var current = initialUrl
        repeat(MAX_REDIRECTS + 1) {
            if (!current.isHttps) throw Problem("更新请求必须使用 HTTPS 地址")
            val request = Request.Builder()
                .url(current)
                .header("Accept", "application/json, application/vnd.android.package-archive, */*")
                .get()
                .build()
            try {
                return api.perform(
                    request = request,
                    inspect = { response ->
                        if (response.code in REDIRECT_CODES) {
                            val location = response.header("Location")?.trim().orEmpty()
                            val resolved = if (location.isNotEmpty()) current.resolve(location) else null
                            if (resolved == null || !resolved.isHttps) {
                                throw Problem("更新地址重定向无效或非 HTTPS")
                            }
                            throw HttpsRedirectSignal(resolved)
                        }
                    },
                    consume = consume,
                )
            } catch (redirect: HttpsRedirectSignal) {
                current = redirect.nextUrl
            }
        }
        throw Problem("更新地址重定向次数过多")
    }

    companion object {
        const val DEFAULT_MANIFEST_URL = "https://awesomekk.top/chat/version.json"
        const val DEFAULT_PAGE_URL = "https://awesomekk.top/chat/#download"
        const val MAX_MANIFEST_BYTES = 64L * 1024L
        const val MAX_APK_BYTES = 200L * 1024L * 1024L
        private const val MAX_REDIRECTS = 5
        private const val PREFS_NAME = "nyx_updater"
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val manifestJson = Json { ignoreUnknownKeys = true }

        internal fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(32 * 1024)
            file.inputStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) digest.update(buffer, 0, read)
                }
            }
            return digest.digest().toHexLower()
        }

        private fun ByteArray.toHexLower(): String {
            val chars = CharArray(size * 2)
            val digits = "0123456789abcdef"
            for (i in indices) {
                val v = this[i].toInt() and 0xFF
                chars[i * 2] = digits[v ushr 4]
                chars[i * 2 + 1] = digits[v and 0x0F]
            }
            return String(chars)
        }
    }
}
