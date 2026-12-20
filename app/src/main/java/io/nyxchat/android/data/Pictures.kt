package io.nyxchat.android

import android.content.Context
import android.graphics.*
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.File
import okhttp3.Request

class Pictures(private val context: Context, private val dir: File = File(context.filesDir, "pictures")) {
    init { dir.mkdirs() }
    fun file(name: String) = File(dir, name)
    internal fun localFiles() = dir.listFiles().orEmpty().filter { it.isFile && it.canonicalFile.parentFile == dir.canonicalFile }
    fun sweep(refs: List<String>): Long {
        val keep = refs.flatMap { it.images() }.toSet()
        return dir.listFiles().orEmpty().filter { it.isFile && it.name !in keep }.sumOf {
            val size = it.length()
            if (it.delete()) size else 0L
        }
    }

    fun importMedia(uri: Uri): String {
        val resolver = context.contentResolver
        val column = android.provider.OpenableColumns.DISPLAY_NAME
        val displayName = if (uri.scheme == "file") uri.lastPathSegment.orEmpty() else resolver.query(uri, arrayOf(column), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }.orEmpty()
        val kind = MediaKind.parse(resolver.getType(uri), displayName)
        val target = file(uid() + "." + kind.ext)
        try {
            val stream = resolver.openInputStream(uri) ?: throw Problem("无法读取音视频")
            stream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MEDIA_LIMIT) throw Problem("音视频不能超过 12 MiB")
                        output.write(buffer, 0, count)
                    }
                }
            }
            target.checkMedia()
            return target.name
        } catch (e: Exception) {
            target.delete()
            throw e
        }
    }

    fun import(uri: Uri): String {
        val resolver = context.contentResolver
        fun open() = resolver.openInputStream(uri) ?: throw Problem("无法访问图片")
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, opts) }
        var side = maxOf(opts.outWidth, opts.outHeight)
        if (side <= 0) throw Problem("不能识别该图片")
        while (side > 2560) {
            opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
            side /= 2
        }
        opts.inJustDecodeBounds = false
        val bmp = open().use { BitmapFactory.decodeStream(it, null, opts) } ?: throw Problem("图片解码失败")
        val exif = runCatching { open().use { ExifInterface(it) } }.getOrNull()
        val matrix = Matrix().apply {
            if (exif?.isFlipped == true) postScale(-1f, 1f)
            postRotate(exif?.rotationDegrees?.toFloat() ?: 0f)
            val scale = minOf(1f, 1600f / maxOf(bmp.width, bmp.height))
            postScale(scale, scale)
        }
        return save(Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true))
    }

    suspend fun portrait(api: OpenAI, address: String): String {
        val target = link(address.trim())?.takeIf {
            it.isHttps || BuildConfig.DEBUG && it.host in listOf("localhost", "127.0.0.1", "::1")
        } ?: throw Problem("请输入无需登录的 HTTPS 图片直链")
        return api.perform(Request.Builder().url(target).header("Accept", "image/*").build()) { body ->
            val size = 8L * 1024 * 1024
            if (body.contentLength() > size || body.source().request(size + 1)) throw Problem("头像不能超过 8 MiB")
            val temp = File.createTempFile("portrait", ".img", context.cacheDir)
            try {
                temp.outputStream().use { body.byteStream().copyTo(it) }
                import(Uri.fromFile(temp))
            } finally { temp.delete() }
        }
    }

    fun generated(bytes: ByteArray): String {
        val temp = File.createTempFile("drawing", ".img", context.cacheDir)
        try {
            temp.writeBytes(bytes)
            return import(Uri.fromFile(temp))
        } finally { temp.delete() }
    }

    fun save(bitmap: Bitmap): String {
        val name = uid() + ".jpg"
        val target = file(name)
        try {
            target.outputStream().use {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 87, it)) throw Problem("保存图片失败")
            }
            return name
        } catch (error: Exception) {
            target.delete()
            throw error
        }
    }
}

