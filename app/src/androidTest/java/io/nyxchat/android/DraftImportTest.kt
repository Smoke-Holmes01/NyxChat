package io.nyxchat.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.FileDescriptor

class DraftImportTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val vm by lazy { rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] } }
    private val chat = Chat(assistant = "main", draft = "原来的问题")
    private val app get() = vm.app
    private val audio = "RIFF1234WAVE-sample".toByteArray()

    // A real content URI with a paused writer lets us recreate the Activity or
    // change the conversation exactly while the provider is being read.
    private fun pick(label: String, extension: String, bytes: ByteArray, during: () -> Unit, verify: () -> Unit) {
        val workspace = vm
        rule.waitUntil(10000) { workspace.engine.ready.value }
        val dir = File(app.cacheDir, "work-share").apply { mkdirs() }
        val pipe = File(dir, uid() + extension)
        Os.mkfifo(pipe.path, 384)
        val uri = FileProvider.getUriForFile(app, app.packageName + ".capture", pipe)
        val instrument = InstrumentationRegistry.getInstrumentation()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (intent.action == Intent.ACTION_OPEN_DOCUMENT)
                    Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
                else null
        }
        var writer: FileDescriptor? = null
        instrument.addMonitor(monitor)
        try {
            vm.dao.put(chat)
            rule.runOnUiThread { vm.open(chat) }
            rule.waitUntil(8000) { rule.onNode(hasSetTextAction() and hasText(chat.draft)).isDisplayed() }
            rule.onNodeWithContentDescription("扩展功能").performClick()
            rule.waitUntil(8000) { rule.onNodeWithText(label).isDisplayed() }
            rule.onNodeWithText(label).performClick()
            rule.waitUntil(8000) {
                try {
                    writer = Os.open(pipe.path, OsConstants.O_WRONLY or OsConstants.O_NONBLOCK, 0)
                    true
                } catch (e: ErrnoException) {
                    if (e.errno != OsConstants.ENXIO) throw e
                    false
                }
            }
            during()
            val fd = checkNotNull(writer)
            assertEquals(bytes.size, Os.write(fd, bytes, 0, bytes.size))
            Os.close(fd)
            writer = null
            rule.waitUntil(10000) { !vm.imports.busy(chat.id) }
            assertTrue(app.draftFiles.localFiles().isEmpty())
            verify()
        } finally {
            writer?.let { Os.close(it) }
            instrument.removeMonitor(monitor)
            pipe.delete()
            rule.runOnUiThread { vm.newChat("main") }
            val imported = vm.dao.chat(chat.id)?.media.orEmpty().images()
            vm.dao.removeChat(chat.id)
            imported.forEach { app.pictures.file(it).delete() }
        }
    }

    @Test fun documentSurvivesRecreationAndAppendsToNewestText() {
        pick("导入文档", ".txt", "文档的正文".toByteArray(), during = {
            rule.activityRule.scenario.recreate()
            rule.waitUntil(8000) { rule.onNode(hasSetTextAction() and hasText(chat.draft)).isDisplayed() }
            rule.onNode(hasSetTextAction()).performTextInput("补充")
            rule.waitUntil(8000) { vm.dao.chat(chat.id)?.draft == chat.draft + "补充" }
        }) {
            rule.waitUntil(8000) { vm.dao.chat(chat.id)?.draft?.contains("文档的正文") == true }
            val draft = vm.dao.chat(chat.id)!!.draft
            assertTrue(draft.startsWith(chat.draft + "补充\n\n【文件："))
            assertEquals(1, draft.split("文档的正文").size - 1)
            rule.waitUntil(8000) { rule.onNode(hasText(draft) and hasAnyAncestor(isDialog())).isDisplayed() }
            assertTrue(vm.dao.history(chat.id).isEmpty())
        }
    }

    @Test fun audioFollowsItsOriginalConversationAfterSwitch() {
        val other = Chat(assistant = "main", draft = "另一段草稿")
        try {
            pick("音视频", ".wav", audio, during = {
                runBlocking { app.storageAction { app.pictures.sweep(vm.dao.attachments()) } }
                vm.dao.put(other)
                rule.runOnUiThread { vm.open(other) }
                rule.waitUntil(8000) { rule.onNodeWithText(other.draft).isDisplayed() }
            }) {
                rule.waitUntil(8000) { vm.dao.chat(chat.id)?.media != null }
                val original = vm.dao.chat(chat.id)!!
                assertArrayEquals(audio, app.pictures.file(original.media!!.images().single()).readBytes())
                assertEquals(chat.draft, original.draft)
                assertEquals(other, vm.dao.chat(other.id))
                assertEquals(other.id, vm.initial.id)
            }
        } finally {
            vm.dao.removeChat(other.id)
        }
    }

    @Test fun notificationDuringImportKeepsDocumentInOriginalDraft() {
        val other = Chat(assistant = "main", draft = "通知对应的草稿")
        try {
            pick("导入文档", ".txt", "切走后收到的文件".toByteArray(), during = {
                vm.dao.put(other)
                app.openIntent(other.id).send()
                rule.waitUntil(10000) {
                    vm.initial.id == other.id && rule.onNode(hasSetTextAction() and hasText(other.draft)).isDisplayed()
                }
            }) {
                assertEquals(other, vm.dao.chat(other.id))
                assertEquals(other.id, vm.initial.id)
                assertNull(vm.imports.review)
                rule.onAllNodes(isDialog()).assertCountEquals(0)
                val saved = vm.dao.chat(chat.id)!!.draft
                assertTrue(saved.startsWith(chat.draft + "\n\n【文件："))
                assertEquals(1, saved.split("切走后收到的文件").size - 1)
                app.openIntent(chat.id).send()
                rule.waitUntil(10000) { rule.onNode(hasSetTextAction() and hasText(saved)).isDisplayed() }
                assertEquals(2, vm.approvalRoute)
                assertTrue(vm.dao.history(chat.id).isEmpty())
                assertTrue(vm.dao.history(other.id).isEmpty())
            }
        } finally {
            vm.dao.removeChat(other.id)
        }
    }

    @Test fun deletionDuringReadCannotRestoreChatOrLeakFile() {
        val before = app.pictures.localFiles().toSet()
        pick("音视频", ".wav", audio, during = {
            rule.runOnUiThread { vm.newChat("main") }
            vm.engine.deleteChat(chat.id)
            rule.waitUntil(8000) { vm.dao.chat(chat.id) == null }
        }) {
            assertNull(vm.dao.chat(chat.id))
            assertEquals(before, app.pictures.localFiles().toSet())
        }
    }

    @Test fun newerRevisionWinsOverLateDocument() {
        val revised = chat.copy(revision = 1L, draft = "回退后的草稿")
        pick("导入文档", ".txt", "过期内容".toByteArray(), during = {
            vm.dao.put(revised)
            rule.waitUntil(8000) { rule.onNodeWithText(revised.draft).isDisplayed() }
        }) {
            assertEquals(revised, vm.dao.chat(chat.id))
            assertNull(vm.imports.review)
            rule.onAllNodes(isDialog()).assertCountEquals(0)
        }
    }

    @Test fun transferredConversationRejectsFormerOwnersFile() {
        val owner = Assistant(name = "接收助手")
        val transferred = chat.copy(assistant = owner.id)
        try {
            pick("导入文档", ".txt", "原助手的文件".toByteArray(), during = {
                vm.dao.put(owner)
                vm.dao.put(transferred)
            }) {
                assertEquals(transferred, vm.dao.chat(chat.id))
                assertNull(vm.imports.review)
            }
        } finally {
            vm.dao.removeAssistant(owner.id)
        }
    }

    @Test fun restoreInvalidationRejectsLateResultWithSameIdAndRevision() {
        val replacement = chat.copy(draft = "恢复的内容")
        pick("导入文档", ".txt", "旧内容".toByteArray(), during = {
            runBlocking {
                app.storageAction {
                    vm.dao.put(replacement)
                    vm.imports.invalidate()
                }
            }
        }) {
            assertEquals(replacement, vm.dao.chat(chat.id))
            assertNull(vm.imports.review)
        }
    }

    @Test fun combinedMediaLimitCountsExistingBytesAndCleansUpRejectedCopy() {
        val existing = app.pictures.file(uid() + ".wav")
        java.io.RandomAccessFile(existing, "rw").use {
            it.write(audio)
            it.setLength(MEDIA_LIMIT - audio.size + 1)
        }
        val full = chat.copy(media = existing.name)
        val before = app.pictures.localFiles().toSet()
        try {
            pick("音视频", ".wav", audio, during = { vm.dao.put(full) }) {
                assertEquals(full, vm.dao.chat(chat.id))
                assertEquals(before, app.pictures.localFiles().toSet())
                assertEquals(MEDIA_LIMIT - audio.size + 1, existing.length())
            }
        } finally {
            existing.delete()
        }
    }

    @Test fun seventhMediaFileIsDiscardedAndOtherSixArePreserved() {
        val names = List(6) { uid() + ".wav" }
        names.forEach { app.pictures.file(it).writeBytes(audio) }
        val full = chat.copy(media = names.joinToString(","))
        val before = app.pictures.localFiles().toSet()
        try {
            pick("音视频", ".wav", audio, during = { vm.dao.put(full) }) {
                assertEquals(full, vm.dao.chat(chat.id))
                assertEquals(before, app.pictures.localFiles().toSet())
                names.forEach { assertArrayEquals(audio, app.pictures.file(it).readBytes()) }
            }
        } finally {
            names.forEach { app.pictures.file(it).delete() }
        }
    }

    @Test fun failedGalleryBatchLeavesNoPartialImagesAndCanRetry() {
        val workspace = vm
        rule.waitUntil(10000) { workspace.engine.ready.value }
        val original = vm.initial
        val before = app.pictures.localFiles().toSet()
        val dir = File(app.cacheDir, "work-share").apply { mkdirs() }
        val good = File.createTempFile("valid", ".jpg", dir)
        val bad = File.createTempFile("broken", ".jpg", dir)
        val bitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        good.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()
        bad.writeText("not an image")
        fun choose(vararg files: File) {
            val uris = files.map { FileProvider.getUriForFile(app, app.packageName + ".capture", it) }
            rule.runOnUiThread {
                assertTrue(vm.imports.begin(DraftSource.GALLERY, original, messageCount = 0))
                assertFalse(vm.imports.begin(DraftSource.MEDIA, original, messageCount = 0))
                vm.imports.finish(DraftSource.GALLERY, uris)
            }
            rule.waitUntil(8000) { !vm.imports.busy(original.id) }
            assertTrue(app.draftFiles.localFiles().isEmpty())
        }
        try {
            choose(good, bad)
            assertTrue(vm.dao.chat(original.id)?.pictures.isNullOrEmpty())
            assertEquals(before, app.pictures.localFiles().toSet())
            choose(good)
            val name = vm.dao.chat(original.id)!!.pictures.images().single()
            assertTrue(app.pictures.file(name).length() > 0)
            assertTrue(vm.dao.history(original.id).isEmpty())
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            val names = vm.dao.chat(original.id)?.pictures.orEmpty().images()
            vm.dao.removeChat(original.id)
            names.forEach { app.pictures.file(it).delete() }
            good.delete()
            bad.delete()
        }
    }
}
