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
    private val base = File(context.noBackupFilesDir, "ubuntu-24")
    private val native = File(context.applicationInfo.nativeLibraryDir)
    private val installer = Ubuntu(context, base)
    fun ready() = installer.ready("manual")
    fun install() = installer.install("manual")

    fun spawn(id: String, command: String?): Job {
        check(ready()) { "请先在 Linux 终端中安装 Ubuntu" }
        val root = installer.install(id)
        val args = mutableListOf(File(native, "libproot.so").path, "--kill-on-exit", "--link2symlink", "-0", "-r", root.path,
            "-w", "/workspace", "-b", "/dev/null", "-b", "/dev/urandom", "-b", "/dev/random",
            "-b", "/dev/zero", "-b", "/dev/tty")
        // Avoid exposing other processes' command lines, file descriptors and memory.
        for (name in listOf("cpuinfo", "meminfo", "version", "uptime", "stat", "loadavg", "sys/kernel/osrelease")) {
            if (File("/proc/$name").canRead()) args.addAll(listOf("-b", "/proc/$name"))
        }
        args.addAll(listOf("/bin/bash", "--noprofile", "--norc"))
        if (command == null) args.add("-i") else {
            require(command.isNotBlank() && command.length <= 16000 && '\u0000' !in command)
            args.addAll(listOf("-c", command))
        }
        val vars = listOf("PROOT_LOADER=" + File(native,"libloader.so").path, "PROOT_TMP_DIR=" + context.cacheDir,
            "HOME=/root", "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", "TERM=dumb",
            "LANG=C.UTF-8", "TMPDIR=/tmp", "USER=root", "PS1=ubuntu:\\w # ", "DEBIAN_FRONTEND=noninteractive")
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
