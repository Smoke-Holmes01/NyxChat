package io.nyxchat.android

import android.graphics.Bitmap
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlinx.coroutines.flow.first

class ProviderTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun encryptedHeadersBalanceAndAllDiagnosticRequests() {
        LocalModel().use { server ->
            val draft = deepSeek.copy(base = server.base, balanceUnit = "CNY")
            val provider = draft.copy(encryptedKey = Vault.seal("fake-migration-test", draft.id))
                .withHeaders("""{"X-Project":"test-header"}""")
            assertFalse("test-header" in provider.sealedHeaders!!)
            assertThrows(Problem::class.java) { provider.copy(base = "https://example.org").headersText() }
            val api = OpenAI { error("unexpected photo") }
            val target = Target(Model(provider = provider.id, remote = "test"), provider)
            runBlocking {
                api.probe(provider, Options())
                assertEquals(0, server.headerCount)
                assertFalse(server.receivedTestKey)
                assertEquals("19.30 CNY", api.balance(provider))
                assertTrue(server.receivedTestKey)
                assertEquals("test-vision", api.models(provider, Vault.open(provider)).single().name)
                assertEquals("收到！", api.diagnose(target, TestMode.STREAM) {})
                assertEquals("OK", api.diagnose(target, TestMode.SINGLE) {})
                assertTrue("nyx_time" in api.diagnose(target, TestMode.TOOL) {})
                assertEquals(5, server.headerCount)
                assertEquals(6, server.requests.size)
                server.wrongMode = true
                val failure = runCatching { api.diagnose(target, TestMode.STREAM) {} }.exceptionOrNull()
                assertTrue(failure is Problem && "未通过流式" in failure.detail)
            }
        }
    }

    @Test fun qrFromAlbumMakesSeparateDisabledProviderAndNeverChangesDefault() {
        val original = Provider(name = "服务商", encryptedKey = "not-real")
        val model = Model(provider = original.id, remote = "sample", vision = true)
        val raw = original.card(listOf(model)).encode()
        val bmp = providerQr(raw)
        val photo = File(File(app.cacheDir, "camera").apply { mkdirs() }, uid() + ".png")
        val decoded = try {
            photo.outputStream().use { assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val uri = FileProvider.getUriForFile(app, app.packageName + ".capture", photo)
            readProviderImage(app, uri)
        } finally { photo.delete(); bmp.recycle() }
        assertEquals(raw, decoded)
        val db = openNyxDatabase(app, null)
        try {
            val dao = db.store()
            dao.put(original)
            dao.put(model)
            dao.restoreOptions(Options(global = model.id))
            val card = decodeProviderCard(decoded).copy(apiKey = "test-import")
            val added = db.importCard(card, false)
            assertFalse(added.enabled)
            assertEquals("", Vault.open(added))
            assertEquals("test-import", Vault.open(db.importCard(card, true)))
            assertEquals(original, dao.provider(original.id))
            assertEquals(true, dao.forProvider(added.id).single().vision)
            assertEquals(3, dao.allProviders().size)
            assertEquals(model.id, runBlocking { dao.options().first() }?.global)
        } finally { db.close() }
    }
}
