package io.nyxchat.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.*

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.zxing.*
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal fun providerQr(text: String): Bitmap {
    if (text.toByteArray().size > 2600) throw Problem("配置较长，请使用 JSON 文件或减少分享的模型")
    val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 900, 900,
        mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to 4))
    val pixels = IntArray(code.width * code.height) {
        if (code[it % code.width, it / code.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    return Bitmap.createBitmap(pixels, code.width, code.height, Bitmap.Config.ARGB_8888)
}

private fun readQr(source: LuminanceSource): String? {
    val hints = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.CHARACTER_SET to "UTF-8")
    for (image in listOf(source, source.invert())) {
        try { return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(image)), hints).text }
        catch (_: ReaderException) { /* try the other contrast */ }
    }
    return null
}

internal fun readQrBitmap(bitmap: Bitmap): String {
    val w = bitmap.width
    val h = bitmap.height
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    return readQr(RGBLuminanceSource(w, h, pixels)) ?: throw Problem("未识别到二维码，请裁剪或更换清晰图片")
}

internal fun readProviderImage(context: Context, uri: Uri): String {
    fun stream() = context.contentResolver.openInputStream(uri) ?: throw Problem("无法读取图片")
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    stream().use { BitmapFactory.decodeStream(it, null, options) }
    if (options.outWidth <= 0 || options.outHeight <= 0) throw Problem("无法读取二维码图片")
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 1800)
        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
    options.inJustDecodeBounds = false
    val bitmap = stream().use { BitmapFactory.decodeStream(it, null, options) } ?: throw Problem("图片解码失败")
    try { return readQrBitmap(bitmap) } finally { bitmap.recycle() }
}

private fun scanFrame(image: ImageProxy): String? {
    val y = image.planes.first()
    val data = ByteArray(image.width * image.height)
    val raw = y.buffer.duplicate()
    val start = raw.position()
    for (row in 0 until image.height) {
        raw.position(start + row * y.rowStride)
        raw.get(data, row * image.width, image.width)
    }
    return readQr(PlanarYUVLuminanceSource(data, image.width, image.height, 0, 0, image.width, image.height, false))
}

@Composable
internal fun ProviderScanner(close: () -> Unit, result: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var surface by remember { mutableStateOf<SurfaceRequest?>(null) }
    var unavailable by remember { mutableStateOf(false) }
    DisposableEffect(owner) {
        val future = ProcessCameraProvider.getInstance(context)
        val main = ContextCompat.getMainExecutor(context)
        val worker = Executors.newSingleThreadExecutor()
        val preview = Preview.Builder().build()
        val analyze = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        val active = AtomicBoolean(true)
        val found = AtomicBoolean(false)
        var provider: ProcessCameraProvider? = null
        future.addListener({
            if (active.get()) try {
                val camera = future.get()
                provider = camera
                preview.setSurfaceProvider { if (active.get()) surface = it else it.willNotProvideSurface() }
                analyze.setAnalyzer(worker) { frame ->
                    try {
                        if (active.get() && !found.get()) scanFrame(frame)?.let { value ->
                            if (found.compareAndSet(false, true)) main.execute { if (active.get()) result(value) }
                        }
                    } catch (_: RuntimeException) { /* ignore incomplete frames */ }
                    finally { frame.close() }
                }
                val selector = if (camera.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
                    CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                camera.bindToLifecycle(owner, selector, preview, analyze)
            } catch (_: Exception) { unavailable = true }
        }, main)
        onDispose {
            active.set(false)
            analyze.clearAnalyzer()
            provider?.unbind(preview, analyze)
            worker.shutdown()
        }
    }
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                TopBackBar("扫描服务商二维码", onBack = close)
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    val current = surface
                    if (unavailable) Text("无法使用摄像头，可返回从相册导入")
                    else if (current == null) CircularProgressIndicator()
                    else CameraXViewfinder(current, Modifier.fillMaxSize())
                }
                Text("将二维码放入画面中，识别过程在本机完成", Modifier.padding(16.dp))
            }
        }
    }
}
