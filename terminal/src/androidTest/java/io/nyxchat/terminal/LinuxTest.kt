package io.nyxchat.terminal

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinuxTest {
    private val linux = Linux(InstrumentationRegistry.getInstrumentation().targetContext)
    private fun Job.await(test: () -> Boolean) {
        val end = System.currentTimeMillis() + 10000
        while (!test()) {
            if (System.currentTimeMillis() > end) fail("exit=$exit " + text())
            Thread.sleep(50)
        }
    }
    @Test fun shellAndExit() {
        linux.install()
        val job = linux.spawn("manual", "pwd; cat /etc/os-release; printf '测试' | wc -c; exit 7")
        job.await { job.exit != null }
        assertEquals(job.text(), 7, job.exit)
        assertTrue(job.text(), job.text().contains("NyxLinux") && job.text().contains("/workspace") && job.text().contains("6"))
    }

    @Test fun scopedGuestCanAllocateAndPipeAcrossManyPages() {
        linux.install()
        val job = linux.spawn("c".repeat(64),
            """awk 'BEGIN {for(i=0;i<8192;i++) a[i]=i; for(i=0;i<8192;i++) print a[i]}' | gzip | gzip -d | wc -l""")
        try {
            job.await { job.exit != null }
            assertEquals(job.text(), 0, job.exit)
            assertEquals("8192", job.text().trim())
        } finally { job.stop() }
    }

    @Test fun newGuestOnlyLinksInstalledCommands() {
        linux.install()
        val id = java.util.UUID.randomUUID().toString().replace("-", "").repeat(2)
        val job = linux.spawn(id, "/bin/busybox --list")
        job.await { job.exit != null }
        assertEquals(job.text(), 0, job.exit)
        val available = job.text().lineSequence().map { it.trim() }.toSet()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bin = java.io.File(context.noBackupFilesDir, "linux-v1/$id/bin")
        val links = bin.list()!!.toSet() - "busybox"
        assertTrue("Missing applets: ${links - available}", available.containsAll(links))
        assertTrue(links.containsAll(listOf("sh", "awk", "cat", "tr", "gzip", "wc", "vi")))
        val small = android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE) == 4096L
        val arm = android.os.Build.SUPPORTED_ABIS.first() == "arm64-v8a"
        assertEquals(!small && !arm, "xz" in links)
        for (name in listOf("printenv", "split", "cksum", "nohup", "comm")) {
            assertEquals(name, small || arm, name in links)
        }
    }

    @Test fun stopAlsoEndsChildren() {
        linux.install()
        val job = linux.spawn("manual", "sleep 60 & echo CHILD=\$!; wait")
        try {
            job.await { "CHILD=" in job.text() }
            val child = Regex("CHILD=(\\d+)").find(job.text())!!.groupValues[1].toInt()
            android.system.Os.kill(child, 0)
            job.stop()
            job.await { job.exit != null }
            job.await { runCatching { android.system.Os.kill(child, 0) }.isFailure }
        } finally { job.stop() }
    }

    @Test fun tabsAndInput() {
        linux.install()
        val one = linux.spawn("manual", null)
        val two = linux.spawn("manual", "sleep 60")
        try {
            one.await { "nyx" in one.text() || one.exit != null }
            assertNull(one.text(), one.exit)
            one.input("echo test | tr a-z A-Z\n")
            one.await { "TEST" in one.text() }
            one.input("exit\n")
            one.await { one.exit != null }
            assertNull(two.text(), two.exit)
            two.stop()
            two.await { two.exit != null }
        } finally { one.stop(); two.stop() }
    }
}
