package io.nyxchat.android

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Opt-in test on a disposable emulator. Only the unique fixture photo is selected. */
class QrPickerTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun click(label: String) {
        rule.waitUntil(12000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        val button = rule.onNodeWithText(label)
        if (label == "从相册识别") button.performScrollTo()
        button.assertIsDisplayed().performClick()
    }

    private fun chooseFixture(name: String, attempt: Int): Boolean {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val root = automation.rootInActiveWindow ?: return false
        if (root.packageName?.toString() !in setOf("com.android.documentsui", "com.google.android.documentsui")) return false
        fun select(label: String): Boolean {
            var item = root.findAccessibilityNodeInfosByText(label).firstOrNull {
                it.isVisibleToUser && (it.text?.toString() == label || it.contentDescription?.toString() == label)
            } ?: return false
            while (!item.isClickable) item = item.parent ?: return false
            return item.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        // DocumentsUI's grid item is not clickable via accessibility. Its separate
        // preview icon also mentions the filename but doesn't select the document.
        val tile = root.findAccessibilityNodeInfosByText(name).singleOrNull {
            it.isVisibleToUser && (it.text?.toString() == name ||
                it.contentDescription?.toString()?.substringBefore(',') == name)
        }
        if (tile != null) {
            // Let the drawer finish closing before tapping the newly loaded grid.
            automation.waitForIdle(400, 5000)
            if (!tile.refresh() || !tile.isVisibleToUser ||
                tile.contentDescription?.toString()?.substringBefore(',') != name && tile.text?.toString() != name)
                return false
            val bounds = Rect().also(tile::getBoundsInScreen)
            if (bounds.isEmpty) return false
            val tap = automation.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}")
            android.os.ParcelFileDescriptor.AutoCloseInputStream(tap).use { it.readBytes() }
            val deadline = SystemClock.elapsedRealtime() + 5000
            while (SystemClock.elapsedRealtime() < deadline) {
                if (automation.rootInActiveWindow?.packageName?.toString() == "io.nyxchat.android") return true
                Thread.sleep(100)
            }
            fail("DocumentsUI did not return to NyxChat after selecting the PNG")
        }
        // Recents can be empty before the media index refreshes on a new emulator.
        if (attempt == 8 && !select("Show roots")) select("显示根目录")
        if (attempt in 10..14 && !select("Downloads")) select("下载")
        return false
    }

    @Test fun openSystemPickerAndReviewBeforeImport() {
        assumeTrue(Build.VERSION.SDK_INT >= 29 && Build.MODEL.startsWith("sdk_gphone") &&
            InstrumentationRegistry.getArguments().getString("qrPicker") == "local")
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(12000) { vm.engine.ready.value }
        val original = vm.options.value.global
        val name = "NyxQr-" + uid().take(8)
        val filename = "$name.png"
        val provider = Provider(name = name, base = "https://sample.invalid/v1")
        val model = Model(provider = provider.id, remote = "qr-test", alias = "图片模型", window = 4096)
        val resolver = vm.app.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            val bitmap = providerQr(provider.card(listOf(model)).encode())
            try {
                checkNotNull(resolver.openOutputStream(uri)).use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            rule.runOnUiThread { vm.page = Page.PROVIDERS }
            click("导入")
            click("从相册识别")
            val end = SystemClock.elapsedRealtime() + 20000
            var attempt = 0
            while (!chooseFixture(filename, ++attempt)) {
                if (SystemClock.elapsedRealtime() > end) fail("Fixture was not visible in DocumentsUI")
                Thread.sleep(250)
            }
            rule.waitUntil(15000) {
                rule.onAllNodesWithText("确认导入服务商")
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            rule.onNodeWithText(name).assertExists()
            rule.onNodeWithText("qr-test").assertExists()
            assertTrue(vm.dao.allProviders().none { it.name == name })
            click("新建并停用")
            rule.waitUntil(10000) { vm.providers.value.any { it.name == name } }
            val saved = vm.dao.allProviders().single { it.name == name }
            assertFalse(saved.enabled)
            assertEquals("", saved.encryptedKey)
            assertEquals(provider.base, saved.base)
            assertEquals(original, vm.options.value.global)
            val added = vm.dao.forProvider(saved.id).single()
            assertEquals(model.alias, added.alias)
            assertEquals(model.window, added.window)
        } finally {
            resolver.delete(uri, null, null)
            vm.dao.allProviders().singleOrNull { it.name == name && it.base == provider.base }?.let {
                vm.dao.removeModelsForProvider(it.id)
                vm.dao.removeProvider(it.id)
            }
        }
    }
}
