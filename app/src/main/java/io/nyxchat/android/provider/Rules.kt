package io.nyxchat.android

import android.app.Application
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptSandbox
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Only data is passed to a fresh AndroidX isolate. No network or app bridge. */
object LocalScript {
    private lateinit var app: Application
    private val lock = Mutex()
    fun install(application: Application) { app = application }

    suspend fun evaluate(script: String): String = lock.withLock {
        withContext(Dispatchers.IO) {
            if (!JavaScriptSandbox.isSupported())
                throw Problem("此设备不支持隔离运行 JavaScript，请更新系统 WebView 或切换服务")
            if (script.toByteArray().size > 720000) throw Problem("规则输入过大，请缩小响应范围")
            val connection = JavaScriptSandbox.createConnectedInstanceAsync(app)
            try {
                connection.get(8, TimeUnit.SECONDS).use { box ->
                    if (!box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_TERMINATION))
                        throw Problem("此 WebView 无法中止脚本，请先更新")
                    val parameters = IsolateStartupParameters()
                    if (box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE)) {
                        parameters.setMaxHeapSizeBytes(24L * 1024 * 1024)
                    } else throw Problem("此 WebView 无法限制脚本内存，请先更新")
                    if (box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)) {
                        parameters.setMaxEvaluationReturnSizeBytes(192 * 1024)
                    } else throw Problem("此 WebView 无法限制脚本返回值，请先更新")
                    box.createIsolate(parameters).use { isolate ->
                        runInterruptible { isolate.evaluateJavaScriptAsync(script).get(3, TimeUnit.SECONDS) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Problem) {
                throw e
            } catch (_: TimeoutException) {
                throw Problem("JavaScript 执行超时")
            } catch (_: Exception) {
                throw Problem("JavaScript 执行失败，请检查规则和返回值")
            } finally {
                if (!connection.isDone) connection.cancel(true)
            }
        }
    }
}

internal suspend fun WebAccess.transform(input: String, limit: Int, raw: String?): JsonElement {
    val phase = if (raw == null) "request" else "response"
    val program = """
        JSON.stringify((function(phase,input,limit,raw) {
        "use strict";
        $rule
        })("$phase",${JsonPrimitive(input)},$limit,${JsonPrimitive(raw)}))
    """.trimIndent()
    return Json.parseToJsonElement(LocalScript.evaluate(program))
}
