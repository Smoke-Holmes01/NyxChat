package io.nyxchat.terminal

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.system.Os
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Only unpacks the pinned official Ubuntu Base tarballs. Links are created last. */
internal class Ubuntu(private val app: Context, private val base: File) {
    private val arm = Build.SUPPORTED_ABIS.first() == "arm64-v8a"
    private val arch = if (arm) "arm64" else "amd64"
    private val sha = if (arm) "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2"
        else "e77b6f10c2590cef872b33ee9f635a0e3fd1f57fb074c0e52b5c7f56147a0c86"
    private val archive = File(base, "ubuntu-$arch.tar.gz")
    private fun root(id: String): File {
        require(id == "manual" || id.matches(Regex("[0-9a-f]{64}")))
        return File(base, id)
    }
    fun ready(id: String) = File(root(id), "usr/bin/bash").isFile

    private fun verified(file: File): Boolean {
        if (!file.isFile || file.length() !in 1L..40_000_000L) return false
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                hash.update(buf, 0, n)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) } == sha
    }

    private fun download() {
        if (verified(archive)) return
        val tmp = File.createTempFile("ubuntu", ".part", base)
        try {
            val client = OkHttpClient.Builder().readTimeout(40, TimeUnit.SECONDS)
                .callTimeout(8, TimeUnit.MINUTES).followSslRedirects(false).build()
            val request = Request.Builder().url("https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-$arch.tar.gz").build()
            client.newCall(request).execute().use { r ->
                check(r.isSuccessful) { "Ubuntu 下载失败 · HTTP ${r.code}" }
                val source = r.body.byteStream()
                tmp.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val n = source.read(buf)
                        if (n < 0) break
                        total += n
                        check(total <= 40_000_000L) { "镜像大小异常" }
                        out.write(buf, 0, n)
                    }
                }
            }
            check(verified(tmp)) { "Ubuntu 镜像校验失败，请重新下载" }
            Os.rename(tmp.path, archive.path)
        } catch (e: IOException) {
            throw IOException("Ubuntu 下载失败，请检查网络和存储空间后重试", e)
        } finally { tmp.delete() }
    }

    fun install(id: String): File {
        val root = root(id)
        if (ready(id)) return root
        check(File(app.applicationInfo.nativeLibraryDir, "libproot.so").canExecute()) { "当前设备无法运行 PRoot" }
        base.mkdirs()
        check(base.usableSpace > 200_000_000L) { "请预留至少 200 MB 空间" }
        download()
        val stage = File(base, ".stage-$id")
        if (stage.exists()) clean(stage)
        check(stage.mkdir())
        try {
            unpack(stage)
            for (dir in listOf("workspace", "proc/sys/kernel", "dev", "tmp", "root", "var/tmp")) File(stage, dir).mkdirs()
            for (device in listOf("null","zero","random","urandom","tty")) File(stage, "dev/$device").createNewFile()
            val cm = app.getSystemService(ConnectivityManager::class.java)
            val dns = cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty().mapNotNull { it.hostAddress }.take(3)
            File(stage, "etc/resolv.conf").writeText(dns.ifEmpty { listOf("1.1.1.1","8.8.8.8") }.joinToString("") { "nameserver $it\n" })
            File(stage, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")
            File(stage, "etc/apt/apt.conf.d/99nyx").writeText(
                "APT::Sandbox::User \"root\";\nAcquire::Languages \"none\";\nDpkg::Use-Pty \"0\";\n")
            check(File(stage, "usr/bin/bash").isFile && stage.renameTo(root)) { "无法提交 Ubuntu 文件系统" }
            return root
        } finally { if (stage.exists()) clean(stage) }
    }

    private fun clean(dir: File) {
        java.nio.file.Files.walk(dir.toPath()).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { java.nio.file.Files.deleteIfExists(it) }
        }
    }

    private fun unpack(dir: File) {
        fun local(path: String): File {
            require(path.isNotBlank() && !path.startsWith('/') && ".." !in path.split('/'))
            return File(dir, path)
        }
        val links = mutableListOf<Triple<File, String, Boolean>>()
        DataInputStream(GZIPInputStream(archive.inputStream().buffered(), 65536).buffered()).use { input ->
            val header = ByteArray(512)
            val buffer = ByteArray(65536)
            fun field(start: Int, size: Int) = String(header, start, size, Charsets.UTF_8).substringBefore('\u0000')
            while (true) {
                input.readFully(header)
                if (header.all { it == 0.toByte() }) break
                val file = local(field(0, 100))
                val length = field(124, 12).trim().toInt(8)
                val mode = field(100, 8).trim().toInt(8)
                if (header[156].toInt().toChar() == 'x') {
                    // Both pinned archives use PAX extensions only for timestamps.
                    input.readFully(buffer, 0, ((length + 511) / 512) * 512)
                    continue
                }
                file.parentFile!!.mkdirs()
                when (header[156].toInt().toChar()) {
                    '5' -> file.mkdirs()
                    '1','2' -> links.add(Triple(file, field(157, 100), header[156].toInt() == 49))
                    '0' -> {
                        var left = length
                        file.outputStream().use { out ->
                            while (left > 0) {
                                val n = minOf(left, buffer.size)
                                input.readFully(buffer, 0, n)
                                out.write(buffer, 0, n)
                                left -= n
                            }
                        }
                        if (mode and 64 != 0) check(file.setExecutable(true, true))
                        input.readFully(buffer, 0, (512 - length % 512) % 512)
                    }
                    else -> error("不支持的 Ubuntu 镜像格式")
                }
            }
        }
        links.forEach { (file, target, hard) ->
            if (hard) local(target).copyTo(file).also { it.setExecutable(true, true) }
            else Os.symlink(target, file.path)
        }
    }
}
