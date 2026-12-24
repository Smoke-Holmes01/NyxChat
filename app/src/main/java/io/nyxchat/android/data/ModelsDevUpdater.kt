package io.nyxchat.android

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

private object NotModifiedSignal : RuntimeException()

/**
 * Loads the bundled or cached models.dev snapshot into [ModelRegistry] and refreshes
 * it silently in the background every 4 hours using HTTP ETag conditional requests
 * through [OpenAI.perform] so user proxy settings are respected.
 */
internal class ModelsDevUpdater internal constructor(
    private val api: OpenAI,
    private val dir: File,
    private val openBundledAsset: () -> InputStream,
    private val catalogUrl: String = DEFAULT_API_URL,
    private val isInstrumentationTest: () -> Boolean = ::detectInstrumentationTest,
) {
    internal constructor(context: Context, api: OpenAI) : this(
        api = api,
        dir = File(context.filesDir, "models_dev"),
        openBundledAsset = { context.assets.open(ASSET_NAME) },
    )

    private val dataFile = File(dir, "api.json")
    private val etagFile = File(dir, "etag")
    private val loadStarted = AtomicBoolean(false)
    private val localLoaded = CompletableDeferred<Unit>()

    fun ensureLocalLoaded() {
        if (!loadStarted.compareAndSet(false, true)) return
        try {
            loadLocal()
        } finally {
            localLoaded.complete(Unit)
        }
    }

    suspend fun awaitLocalLoaded() {
        if (!localLoaded.isCompleted) {
            withContext(Dispatchers.IO) { ensureLocalLoaded() }
        }
        localLoaded.await()
    }

    suspend fun start() = withContext(Dispatchers.IO) {
        awaitLocalLoaded()
        if (isInstrumentationTest()) return@withContext
        val lastChecked = if (etagFile.isFile) etagFile.lastModified() else 0L
        if (System.currentTimeMillis() - lastChecked >= REFRESH_INTERVAL_MS) {
            try {
                refresh(useEtag = dataFile.isFile)
            } catch (_: Throwable) {
                // Keep bundled/cached catalog silently when offline or upstream fails.
            }
        }
    }

    private fun loadLocal(): Boolean {
        if (dataFile.isFile) {
            val cached = runCatching { dataFile.inputStream().use { ModelsDevCatalog.decode(it) } }.getOrNull()
            if (cached != null && cached.size >= MIN_CATALOG_SIZE) {
                ModelRegistry.installCatalog(cached)
                return true
            }
            dataFile.delete()
        }
        runCatching { openBundledAsset().use { ModelsDevCatalog.decode(it) } }
            .onSuccess { ModelRegistry.installCatalog(it) }
        return false
    }

    internal suspend fun refresh(useEtag: Boolean): Boolean = withContext(Dispatchers.IO) {
        val etag = if (useEtag && etagFile.isFile) etagFile.readText().trim().ifBlank { null } else null
        val request = Request.Builder()
            .url(catalogUrl)
            .apply { if (etag != null) header("If-None-Match", etag) }
            .get()
            .build()
        var responseEtag: String? = null
        try {
            val catalog = api.perform(
                request = request,
                responseHeaders = { headers -> responseEtag = headers["ETag"] },
                inspect = { response ->
                    if (response.code == 304) throw NotModifiedSignal
                },
            ) { body ->
                if (body.source().request(MAX_RESPONSE_BYTES + 1L)) {
                    throw Problem("模型目录响应过大")
                }
                body.byteStream().use { ModelsDevCatalog.decode(it) }
            }
            if (catalog.size < MIN_CATALOG_SIZE) return@withContext false

            dir.mkdirs()
            val tmp = File(dir, "api.json.tmp")
            tmp.outputStream().use { catalog.encodeTo(it) }
            if (!tmp.renameTo(dataFile)) {
                tmp.copyTo(dataFile, overwrite = true)
                tmp.delete()
            }
            ModelRegistry.installCatalog(catalog)
            markChecked(responseEtag)
            true
        } catch (_: NotModifiedSignal) {
            markChecked(etag)
            false
        }
    }

    private fun markChecked(etag: String?) {
        dir.mkdirs()
        etagFile.writeText(etag.orEmpty())
    }

    companion object {
        const val DEFAULT_API_URL = "https://models.dev/api.json"
        const val ASSET_NAME = "models_dev.json"
        const val MIN_CATALOG_SIZE = 100
        private const val REFRESH_INTERVAL_MS = 4L * 60L * 60L * 1000L
        private const val MAX_RESPONSE_BYTES = 32L * 1024L * 1024L
    }
}
