package io.nyxchat.terminal

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.UUID
import kotlin.concurrent.thread

internal object Pty {
    init { System.loadLibrary("nyxpty") }
    external fun start(args: Array<ByteArray>, vars: Array<ByteArray>): Long
    external fun awaitExit(pid: Int): Int
}

internal class Linux(private val context: Context) {
    private val base = File(context.noBackupFilesDir, "linux-v1")
    private val native = File(context.applicationInfo.nativeLibraryDir)
    private val arch = when {
        Build.SUPPORTED_ABIS.first() == "arm64-v8a" -> "aarch64"
        Os.sysconf(OsConstants._SC_PAGESIZE) == 4096L -> "x86_64-4k"
        else -> "x86_64"
    }
    fun ready() = File(base, "manual/bin/busybox").isFile
    private fun home(id: String): File {
        require(id == "manual" || id.matches(Regex("[a-f0-9]{64}")))
        return File(base, id)
    }
    private fun unpack(binary: File) {
        context.assets.open("linux/$arch").use { input -> binary.outputStream().use { input.copyTo(it) } }
        check(binary.setExecutable(true, true))
    }

    // Replace only the exact 0.8.5 guest shipped by NyxChat. Preserve modified
    // binaries and user files in both manual and per-chat roots.
    private fun upgradeGuest(root: File) {
        if (arch != "x86_64") return
        val bin = File(root, "bin")
        val guest = File(bin, "busybox")
        if (listOf(root, bin).any { Files.isSymbolicLink(it.toPath()) } ||
            !Files.isRegularFile(guest.toPath(), LinkOption.NOFOLLOW_LINKS) || guest.length() != OLD_SIZE) return
        val digest = MessageDigest.getInstance("SHA-256").digest(guest.readBytes())
        if (java.math.BigInteger(1, digest).toString(16) != OLD_HASH) return
        val replacement = File.createTempFile(".guest-", ".tmp", base)
        try {
            unpack(replacement)
            Os.rename(replacement.path, guest.path)
            // Only retire links matching the original installer. Never follow or
            // remove replacements, including scripts installed by the user.
            for (name in ALPINE_ONLY) {
                val link = File(bin, name)
                if (Files.isSymbolicLink(link.toPath()) && Os.readlink(link.path) == "busybox") link.delete()
            }
        } finally {
            replacement.delete()
        }
    }
    private companion object {
        val ALPINE_ONLY = setOf("cksum", "comm", "nohup", "printenv", "split")
        const val OLD_SIZE = 1034600L
        const val OLD_HASH = "2fd1cc59ae8f1f2746dffedc9d4c32d2ee6c8a63d7fc23ffff5abb80a088caff"
    }

    @Synchronized fun install(id: String = "manual") {
        val root = home(id)
        if (root.isDirectory) {
            check(File(root, "bin/busybox").isFile) { "运行环境缺少 BusyBox" }
            upgradeGuest(root)
            return
        }
        check(File(native, "libproot.so").canExecute()) { "此设备不支持已安装的终端架构" }
        val stage = File(base, ".install-" + UUID.randomUUID())
        try {
            for (name in listOf("bin", "etc", "home", "workspace", "lib", "proc", "dev", "tmp", "var/tmp", "usr"))
                check(File(stage, name).mkdirs())
            val binary = File(stage, "bin/busybox")
            unpack(binary)
            for (name in listOf("usr/bin", "usr/sbin", "sbin")) Os.symlink("/bin", File(stage, name).path)
            val tools = """sh ash awk basename cat chmod chown chgrp cksum clear cmp cp cut date dd df diff dirname
                du echo env expr false find fold free grep gunzip gzip head hostname id kill less ln ls md5sum mkdir
                mkfifo mv od paste printenv printf ps pwd readlink realpath rm rmdir sed seq sha1sum sha256sum sleep
                sort split stat strings stty tail tar tee test time timeout touch tr true tty uname uniq unzip vi wc
                which whoami xargs xxd yes zcat [ [[ base64 bc cal comm cp find hexdump more nohup reset rev setsid
                sha512sum shred sync top uptime watch xz xzcat""".split(Regex("\\s+")).distinct()
            for (name in tools) {
                if (arch == "x86_64" && name in ALPINE_ONLY) continue
                if (arch != "x86_64" && name == "xz") continue
                Os.symlink("busybox", File(stage, "bin/$name").path)
            }
            File(stage, "etc/os-release").writeText("NAME=NyxLinux\nID=nyxlinux\nVERSION_ID=1\n")
            File(stage, "etc/passwd").writeText("nyx:x:${Os.getuid()}:${Os.getgid()}:Nyx:/home:/bin/sh\n")
            File(stage, "etc/group").writeText("nyx:x:${Os.getgid()}:nyx\n")
            for (name in listOf("null", "urandom", "zero", "tty")) File(stage, "dev/$name").createNewFile()
            check(stage.renameTo(root)) { "无法提交 Linux 文件系统" }
        } finally {
            // Only discard incomplete installer-owned data. Do not traverse guest symlinks.
            if (stage.exists()) java.nio.file.Files.walk(stage.toPath()).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { java.nio.file.Files.deleteIfExists(it) }
            }
        }
    }

    fun spawn(id: String, command: String?): Job {
        check(ready()) { "请先安装 Linux 环境" }
        install(id)
        val root = home(id)
        val args = mutableListOf(File(native, "libproot.so").path, "--kill-on-exit", "-r", root.path,
            "-w", "/workspace", "-b", "/proc", "-b", "/dev/null", "-b", "/dev/urandom",
            "-b", "/dev/zero", "-b", "/dev/tty", "/bin/sh")
        if (command == null) args.add("-i") else {
            require(command.isNotBlank() && command.length <= 16000 && '\u0000' !in command)
            args.addAll(listOf("-c", command))
        }
        val vars = listOf("PROOT_LOADER=" + File(native,"libloader.so").path, "PROOT_TMP_DIR=" + context.cacheDir,
            "HOME=/home", "PATH=/bin:/usr/bin", "TERM=dumb", "LANG=C.UTF-8", "TMPDIR=/tmp", "USER=nyx", "PS1=nyx $ ")
        fun List<String>.bytes() = map { it.toByteArray() }.toTypedArray()
        return Job(Pty.start(args.bytes(), vars.bytes()))
    }
}

internal class Job(handle: Long) {
    init { check(handle > 0) { "无法创建伪终端" } }
    val pid = (handle ushr 32).toInt()
    private val master = ParcelFileDescriptor.adoptFd(handle.toInt())
    private val output = ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(master.fileDescriptor))
    private val log = StringBuilder()
    @Volatile var exit: Int? = null
        private set
    @Volatile private var reaped = false
    @Volatile var stopped = false
        private set
    fun text(): String = synchronized(log) { log.toString() }
    fun input(text: String) {
        require(text.length <= 4096)
        check(exit == null) { "终端已退出" }
        output.write(text.toByteArray())
        output.flush()
    }
    fun stop() {
        if (reaped || stopped) return
        stopped = true
        runCatching { Os.kill(pid, OsConstants.SIGTERM) }
        thread {
            Thread.sleep(1500)
            if (!reaped) runCatching { Os.kill(-pid, OsConstants.SIGKILL) }
        }
    }
    init {
        val reader = thread(name = "pty-reader") {
            try {
                ParcelFileDescriptor.AutoCloseInputStream(master).reader().use { stream ->
                    val buffer = CharArray(2048)
                    while (true) {
                        val n = stream.read(buffer)
                        if (n < 0) break
                        synchronized(log) {
                            log.append(buffer, 0, n)
                            if (log.length > 32000) log.delete(0, log.length - 32000)
                        }
                    }
                }
            } catch (_: IOException) { /* PTY returns EIO at hangup */ }
        }
        thread(name = "pty-exit") {
            val status = Pty.awaitExit(pid)
            reaped = true
            reader.join(800)
            exit = status
            runCatching { output.close() }
        }
    }
}
