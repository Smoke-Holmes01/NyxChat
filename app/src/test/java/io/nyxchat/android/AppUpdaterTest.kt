package io.nyxchat.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol as HttpProtocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class AppUpdaterTest {
    @get:Rule val temp = TemporaryFolder()

    private fun sha256Of(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun mockApi(handler: (okhttp3.Request) -> Response): OpenAI {
        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .addInterceptor { chain -> handler(chain.request()) }
            .build()
        return OpenAI({ File(temp.root, it) }, { Options() }, client)
    }

    private fun jsonResponse(request: okhttp3.Request, body: String, code: Int = 200): Response =
        Response.Builder()
            .request(request)
            .protocol(HttpProtocol.HTTP_1_1)
            .code(code)
            .message("OK")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun bytesResponse(request: okhttp3.Request, bytes: ByteArray, code: Int = 200): Response =
        Response.Builder()
            .request(request)
            .protocol(HttpProtocol.HTTP_1_1)
            .code(code)
            .message("OK")
            .body(bytes.toResponseBody("application/vnd.android.package-archive".toMediaType()))
            .build()

    @Test fun launchCheckFindsNewerVersionAndRespectsIgnoredVersion() {
        runBlocking {
        val apkBytes = "nyxchat-apk-binary".encodeToByteArray()
        val sha = sha256Of(apkBytes)
        val manifestBody = """
            {
              "versionCode": 55,
              "versionName": "0.9.7",
              "publishedAt": "2026-12-21",
              "apkUrl": "https://awesomekk.top/chat/downloads/NyxChat-0.9.7.apk",
              "pageUrl": "https://awesomekk.top/chat/#download",
              "sha256": "$sha",
              "apkSize": ${apkBytes.size},
              "forceUpdate": false,
              "changelog": "- 新增自动检查更新\n- 内置操作手册技能"
            }
        """.trimIndent()

        val reports = mutableListOf<String>()
        val prefs = MemoryUpdatePrefs()
        val updater = AppUpdater(
            api = mockApi { req -> jsonResponse(req, manifestBody) },
            cacheRoot = temp.newFolder("updates"),
            prefs = prefs,
            currentVersionCode = 54,
            currentVersionName = "0.9.6",
            isInstrumentationTest = { false },
            report = reports::add,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

        val found = updater.checkNow(manual = false)
        assertNotNull(found)
        assertEquals(55, found!!.versionCode)
        assertTrue(updater.state.value is UpdateUiState.Available)

        updater.ignoreVersion(55)
        assertEquals(55, prefs.ignoredVersionCode)
        assertSame(UpdateUiState.Idle, updater.state.value)

        assertNull(updater.checkNow(manual = false))
        assertSame(UpdateUiState.Idle, updater.state.value)

        val manualFound = updater.checkNow(manual = true)
        assertNotNull("Manual update check should override ignored version", manualFound)
        assertTrue(updater.state.value is UpdateUiState.Available)

        val upToDateUpdater = AppUpdater(
            api = mockApi { req -> jsonResponse(req, manifestBody) },
            cacheRoot = temp.newFolder("updates_latest"),
            prefs = MemoryUpdatePrefs(),
            currentVersionCode = 55,
            currentVersionName = "0.9.7",
            isInstrumentationTest = { false },
            report = reports::add,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )
        assertNull(upToDateUpdater.checkNow(manual = true))
        assertTrue(reports.any { "当前已是最新版本" in it })
        }
    }

    @Test fun downloadVerifiesSha256AndRejectsTamperedOrHttpPackages() {
        runBlocking {
        val validBytes = ByteArray(96 * 1024) { idx -> (idx % 251).toByte() }
        val validSha = sha256Of(validBytes)
        val tamperedBytes = validBytes.copyOf().also { it[42] = (it[42].toInt() xor 0xFF).toByte() }

        var serveTampered = false
        val cacheDir = temp.newFolder("dl_cache")
        val updater = AppUpdater(
            api = mockApi { req ->
                bytesResponse(req, if (serveTampered) tamperedBytes else validBytes)
            },
            cacheRoot = cacheDir,
            prefs = MemoryUpdatePrefs(),
            currentVersionCode = 54,
            currentVersionName = "0.9.6",
            isInstrumentationTest = { false },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

        val manifest = UpdateManifest(
            versionCode = 55,
            versionName = "0.9.7",
            apkUrl = "https://awesomekk.top/chat/downloads/NyxChat-0.9.7.apk",
            sha256 = validSha,
            apkSize = validBytes.size.toLong(),
            changelog = "测试更新",
        )

        serveTampered = true
        val tamperError = runCatching { updater.downloadAndVerify(manifest) }.exceptionOrNull()
        assertTrue(tamperError is Problem)
        assertTrue(cacheDir.listFiles().orEmpty().isEmpty())
        val failedState = updater.state.value as UpdateUiState.Available
        assertTrue("SHA-256" in failedState.error.orEmpty())

        serveTampered = false
        val downloaded = updater.downloadAndVerify(manifest)
        assertTrue(downloaded.isFile)
        assertArrayEquals(validBytes, downloaded.readBytes())
        assertTrue(updater.state.value is UpdateUiState.ReadyToInstall)

        assertThrows(Problem::class.java) {
            manifest.copy(apkUrl = "http://awesomekk.top/chat/downloads/NyxChat.apk").validate()
        }
        assertThrows(Problem::class.java) {
            manifest.copy(sha256 = "not-a-valid-sha256").validate()
        }
        }
    }

    @Test fun httpsRedirectFollowedWhileHttpDowngradeRejected() {
        runBlocking {
        val payload = "signed-apk-content".encodeToByteArray()
        val sha = sha256Of(payload)
        var redirectTarget = "https://cdn.awesomekk.top/releases/NyxChat-0.9.7.apk"

        val updater = AppUpdater(
            api = mockApi { req ->
                when (req.url.host) {
                    "awesomekk.top" -> Response.Builder()
                        .request(req)
                        .protocol(HttpProtocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", redirectTarget)
                        .body("".toResponseBody(null))
                        .build()
                    "cdn.awesomekk.top" -> bytesResponse(req, payload)
                    else -> error("Unexpected host: ${req.url}")
                }
            },
            cacheRoot = temp.newFolder("redirect_cache"),
            prefs = MemoryUpdatePrefs(),
            currentVersionCode = 54,
            currentVersionName = "0.9.6",
            isInstrumentationTest = { false },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

        val manifest = UpdateManifest(
            versionCode = 55,
            versionName = "0.9.7",
            apkUrl = "https://awesomekk.top/chat/downloads/latest.apk",
            sha256 = sha,
            apkSize = payload.size.toLong(),
        )

        val okFile = updater.downloadAndVerify(manifest)
        assertArrayEquals(payload, okFile.readBytes())

        okFile.delete()
        redirectTarget = "http://insecure.example.com/NyxChat-0.9.7.apk"
        val downgradeErr = runCatching { updater.downloadAndVerify(manifest) }.exceptionOrNull()
        assertTrue(downgradeErr is Problem)
        }
    }
}
