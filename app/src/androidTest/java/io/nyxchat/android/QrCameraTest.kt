package io.nyxchat.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Use -e qrCamera frame on a disposable AVD, pull nyx-camera.png from external files,
 * then boot the camera AVD with -camera-back imagefile:<path> and run -e qrCamera scan.
 */
class QrCameraTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun scanCameraFrameAndConfirmDisabledProvider() {
        val mode = InstrumentationRegistry.getArguments().getString("qrCamera")
        assumeTrue(mode in listOf("frame", "scan") && Build.HARDWARE.startsWith("ranchu"))
        val provider = Provider(name = "NyxCamera", base = "https://camera.invalid/v1")
        val model = Model(provider = provider.id, remote = "scan-test", window = 8192)
        if (mode == "frame") {
            val qr = providerQr(provider.card(listOf(model)).encode())
            val frame = Bitmap.createBitmap(1080, 1600, Bitmap.Config.ARGB_8888)
            try {
                Canvas(frame).apply {
                    drawColor(Color.WHITE)
                    // The emulator anchors the portrait preview to the left of its square sensor.
                    drawBitmap(qr, null, Rect(80, 575, 530, 1025), null)
                }
                val file = File(rule.activity.getExternalFilesDir(null), "nyx-camera.png")
                file.outputStream().use { assertTrue(frame.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                frame.recycle()
                qr.recycle()
            }
            return
        }
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(12000) { vm.engine.ready.value }
        val original = vm.options.value.global
        fun imported() = vm.dao.allProviders().filter { it.name == provider.name }
        assertTrue(imported().isEmpty())
        fun waitText(text: String) {
            rule.waitUntil(30000) {
                rule.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
        }
        try {
            rule.runOnUiThread { vm.page = Page.PROVIDERS }
            waitText("导入")
            rule.onNodeWithText("导入").performClick()
            waitText("扫描二维码")
            rule.onNodeWithText("扫描二维码").performScrollTo().performClick()
            waitText("确认导入服务商")
            rule.onNodeWithText(provider.name).assertExists()
            rule.onNodeWithText(model.remote).assertExists()
            rule.onNodeWithText("服务地址 · ${provider.base}").assertExists()
            assertTrue(imported().isEmpty())
            rule.onNodeWithText("新建并停用").performClick()
            rule.waitUntil(10000) { vm.providers.value.any { it.name == provider.name } }
            val saved = imported().single()
            assertFalse(saved.enabled)
            assertEquals("", saved.encryptedKey)
            assertEquals(provider.base, saved.base)
            assertEquals(model.window, vm.dao.forProvider(saved.id).single().window)
            assertEquals(original, vm.options.value.global)
        } finally {
            imported().filter { it.base == provider.base }.forEach {
                vm.dao.removeModelsForProvider(it.id)
                vm.dao.removeProvider(it.id)
            }
        }
    }
}
