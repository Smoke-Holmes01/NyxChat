package io.nyxchat.android

import android.graphics.Bitmap
import android.os.Build
import android.util.Base64
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import org.junit.*
import org.junit.Assert.*

/** Seed on the old APK, install -r, then verify on the new APK using the same random token. */
class UpgradeFixtureTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun continueAfterPackageReplacement() {
        val args = InstrumentationRegistry.getArguments()
        val stage = args.getString("upgrade")
        val token = args.getString("fixtureToken").orEmpty()
        Assume.assumeTrue(Build.HARDWARE.startsWith("ranchu") && stage in listOf("seed", "verify") &&
            token.matches(Regex("[a-f0-9]{32}")))
        val app = rule.activity.application as NyxApp
        val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName
        assertEquals(args.getString("expectedVersion"), version)
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(15000) { app.engine.ready.value }
        val dao = app.engine.dao
        val provider = Provider("p-$token", "Upgrade", "http://127.0.0.1:43167/custom/v1")
        val model = Model("m-$token", provider.id, "test-vision", vision = true, window = 8192)
        val owner = Assistant("a-$token", "升级验证", prompt = "assistant-$token", model = model.id)
        val chat = Chat("c-$token", owner.id, title = "升级前的对话", model = model.id, provider = provider.id,
            draft = "draft-$token", pinned = true, customTitle = "升级前的对话")
        val question = "question-$token"
        val reply = "reply-$token"
        fun digest(bytes: ByteArray) = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(bytes), Base64.NO_WRAP or Base64.URL_SAFE)
        if (stage == "seed") {
            assertNull(dao.chat(chat.id))
            assertNull(dao.provider(provider.id))
            assertNull(dao.model(model.id))
            assertNull(dao.assistant(owner.id))
            val bitmap = Bitmap.createBitmap(24, 16, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.rgb(21, 81, 135))
            val image = try { app.pictures.save(bitmap) } finally { bitmap.recycle() }
            val hash = digest(app.pictures.file(image).readBytes())
            app.db.runInTransaction {
                dao.put(provider.copy(encryptedKey = Vault.seal("fake-migration-test", provider.id)))
                dao.put(model)
                dao.put(owner)
                dao.put(chat)
                dao.put(Message("$token-$hash", chat.id, 1, USER, question, image))
                dao.put(Message("reply-$token", chat.id, 2, BOT, reply))
            }
            assertEquals(2, dao.history(chat.id).size)
            return
        }

        val stored = checkNotNull(dao.provider(provider.id))
        assertEquals(provider, stored.copy(encryptedKey = ""))
        assertFalse(stored.encryptedKey.contains("fake-migration-test"))
        assertEquals("fake-migration-test", Vault.open(stored))
        assertEquals(model, dao.model(model.id))
        assertEquals(owner, dao.assistant(owner.id))
        val restored = checkNotNull(dao.chat(chat.id))
        assertEquals(chat, restored.copy(updated = chat.updated, created = chat.created))
        val history = dao.history(chat.id)
        assertEquals(listOf(question, reply), history.map { it.body })
        val image = app.pictures.file(history.first().pictures)
        val bytes = image.readBytes()
        assertEquals("$token-" + digest(bytes), history.first().id)
        rule.runOnUiThread { vm.open(restored) }
        rule.waitUntil(15000) {
            rule.onAllNodes(hasSetTextAction() and hasText(chat.draft)).fetchSemanticsNodes().size == 1
        }
        LocalModel(43167).use { server ->
            assertEquals(stored.base, server.base)
            assertTrue(server.requests.isEmpty())
            app.engine.send(restored, Options(global = model.id, auto = false), chat.draft)
            rule.waitUntil(15000) {
                val rows = dao.history(chat.id)
                rows.size == 4 && rows.last().status == COMPLETE && chat.id !in app.engine.active.value
            }
            val request = server.requests.single()
            assertTrue(server.receivedTestKey)
            for (text in listOf(owner.prompt, question, reply, chat.draft, "image_url"))
                assertTrue("Missing $text", text in request)
            assertTrue(Base64.encodeToString(bytes, Base64.NO_WRAP) in request.replace("\\/", "/"))
            assertEquals(chat.draft, dao.history(chat.id)[2].body)
            assertEquals("", dao.chat(chat.id)?.draft)
        }
    }
}
