package io.nyxchat.android

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import java.io.ByteArrayInputStream
import java.util.Base64

enum class ReadMode(val label: String) {
    PAGE("网页预览"), HTML("HTML 预览"), GRAPH("Mermaid 图表")
}

internal fun hasMath(text: String) = text.contains("\\[") || text.contains("\\(") ||
    text.contains("\$\$") || Regex("""\$(?!\s)[^\n$]{1,2000}\$""").containsMatchIn(text)

private const val READER_BASE = "https://nyx-reader.invalid/"
private val resources = setOf("index.html", "reader.js", "katex/dist/katex.min.css",
    "katex/dist/katex.min.js", "dompurify/dist/purify.min.js", "marked/lib/marked.umd.js",
    "mermaid/dist/mermaid.min.js")
private val fontPath = Regex("katex/dist/fonts/KaTeX_[A-Za-z0-9-]+\\.woff2")

internal fun readerPath(url: String): String? {
    if (!url.startsWith(READER_BASE)) return null
    return url.removePrefix(READER_BASE).takeIf { it in resources || fontPath.matches(it) }
}

@SuppressLint("SetJavaScriptEnabled")
internal fun readerView(context: Context, text: String, mode: ReadMode, dark: Boolean,
                        inline: Boolean, event: (String) -> Unit): WebView {
    val source = Base64.getEncoder().encodeToString(text.toByteArray())
    return WebView(context).apply {
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setSupportZoom(!inline)
            builtInZoomControls = !inline
            displayZoomControls = false
            domStorageEnabled = false
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        webViewClient = object : WebViewClient() {
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                event("nyx-error")
                return true
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                fun deny() = WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(byteArrayOf()))
                val path = readerPath(request.url.toString()) ?: return deny()
                val mime = when (path.substringAfterLast('.')) {
                    "html" -> "text/html"
                    "js" -> "application/javascript"
                    "css" -> "text/css"
                    "woff2" -> "font/woff2"
                    else -> return deny()
                }
                val input = try { context.assets.open("reader/$path") } catch (_: Exception) { return deny() }
                return WebResourceResponse(mime, if (mime == "font/woff2") null else "utf-8", input)
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (url != READER_BASE + "index.html") return
                view.evaluateJavascript("if(window.nyxRead){nyxRead('${mode.name}','$source',$dark,$inline)}else{document.title='nyx-error'}", null)
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView, title: String?) {
                if (title?.startsWith("nyx-") == true) event(title)
            }
        }
        loadUrl(READER_BASE + "index.html")
    }
}

internal fun WebView.readExport(callback: (ByteArray?) -> Unit) {
    evaluateJavascript("window.nyxPng || ''") { result ->
        val encoded = result.orEmpty().trim('"')
        callback(runCatching {
            require(encoded.length in 12..12000000)
            Base64.getDecoder().decode(encoded).also { require(it.size > 8 && it[0] == 0x89.toByte() && it[1] == 80.toByte()) }
        }.getOrNull())
    }
}

@Composable
fun RichPreview(text: String, mode: ReadMode, inline: Boolean = false) {
    val context = LocalContext.current
    val dark = mode != ReadMode.HTML && MaterialTheme.colorScheme.surface.luminance() < .5f
    val scope = rememberCoroutineScope()
    val app = context.applicationContext as NyxApp
    var height by remember(text) { mutableIntStateOf(100) }
    var ready by remember(text, dark, mode) { mutableStateOf(false) }
    var failure by remember(text, dark, mode) {
        mutableStateOf(if (text.length > 300000) "内容过长，已显示原文" else null)
    }
    var exporting by remember { mutableStateOf(false) }
    var png by remember { mutableStateOf<ByteArray?>(null) }
    var page by remember { mutableStateOf<WebView?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val bytes = png
        png = null
        if (uri != null && bytes != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) } }.isSuccess
            }
            app.report(if (ok) "图表已保存" else "保存失败，请检查可用空间")
        }
    }
    LaunchedEffect(exporting) {
        if (exporting) {
            delay(15000)
            exporting = false
            app.report("导出超时，请重试")
        }
    }
    LaunchedEffect(text, dark, mode, ready, failure) {
        if (!ready && failure == null) {
            delay(15000)
            failure = "预览超时，已显示原文"
        }
    }
    fun onEvent(title: String) {
        when {
            title.startsWith("nyx-ready-") -> {
                ready = true
                height = ((title.substringAfterLast('-').toIntOrNull() ?: 150) + 10).coerceIn(32, 600)
            }
            title == "nyx-error" -> failure = "预览失败，已显示原文"
            title == "nyx-export-failed" -> {
                exporting = false
                app.report("图表导出失败，请检查图表内容")
            }
            title == "nyx-exported" && exporting -> page?.readExport {
                exporting = false
                if (it == null) app.report("图表过大或格式无效") else {
                    png = it
                    save.launch("NyxChat-${uid()}.png")
                }
            }
        }
    }
    Column(if (inline) Modifier.fillMaxWidth() else Modifier.fillMaxSize()) {
        val reason = failure
        if (reason != null) {
            Text(reason, color = MaterialTheme.colorScheme.error)
            val bounds = if (inline) Modifier.heightIn(max = 520.dp) else Modifier.weight(1f)
            Column(bounds.verticalScroll(rememberScrollState())) {
                ReadingText(remember(text) { AnnotatedString(text) }, null, MaterialTheme.colorScheme.onSurface)
            }
        } else {
            if (mode == ReadMode.GRAPH && !inline) {
                TextButton({
                    exporting = true
                    page?.evaluateJavascript("document.title='nyx-exporting'; nyxExport()", null)
                }, enabled = ready && !exporting) { Text(if (exporting) "正在导出…" else "导出 PNG") }
            }
            if (!ready) LinearProgressIndicator(Modifier.fillMaxWidth())
            key(text, dark, mode) {
                AndroidView<android.view.View>(factory = { host ->
                    // A provider can be missing or disabled even if its package is installed.
                    try {
                        readerView(host, text, mode, dark, inline, ::onEvent).also { page = it }
                    } catch (_: RuntimeException) {
                        failure = "系统 WebView 不可用，已显示原文"
                        android.view.View(host)
                    }
                }, modifier = if (inline) Modifier.fillMaxWidth().height(height.dp) else Modifier.fillMaxSize(),
                    onRelease = { view ->
                        if (view is WebView) {
                            if (page == view) page = null
                            view.stopLoading()
                            view.webChromeClient = null
                            view.destroy()
                        }
                    })
            }
        }
    }
}

@Composable
fun PreviewButton(text: String, mode: ReadMode, icon: Boolean = false) {
    var open by remember(text) { mutableStateOf(false) }
    if (icon) IconButton({ open = true }, Modifier.size(34.dp)) {
        Icon(NyxIcons.Globe, "网页预览", Modifier.size(18.dp))
    } else TextButton({ open = true }) { Text(mode.label) }
    if (open) Dialog({ open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                TopBackBar(mode.label, onBack = { open = false })
                RichPreview(text, mode)
            }
        }
    }
}
