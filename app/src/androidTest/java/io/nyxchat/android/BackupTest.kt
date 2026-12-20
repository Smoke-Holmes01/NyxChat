package io.nyxchat.android

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import java.io.*

class BackupTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(app.cacheDir, uid()).apply { mkdirs() }
    private val scratch = File(root, "work").apply { mkdirs() }
    private val photos = Pictures(app, File(root, "photos"))
    private val db = openNyxDatabase(app, null)
    private val dao = db.store()
    private val backup = Backup(app, db, photos, scratch)
    private val options = Options(global = "m", theme = 2, threshold = 60, inherit = false)
    private val original = Provider("p", "test", encryptedKey = Vault.seal("fake-migration-test", "p"))
    private val old = Provider("old", encryptedKey = Vault.seal("previous", "old"))
    private val name = photos.save(Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888))

    private fun fixture(provider: Provider = original): ByteArray {
        dao.put(Memory(owner = "main", title = "private note"))
        dao.put(provider)
        dao.put(Model("m", provider.id, "test-vision", vision = true))
        dao.put(Assistant("main", prompt = "abc", model = "m"))
        dao.put(Chat("c", "main", title = "标题", summary = "记忆", through = 1, draft = "草稿", pictures = name,
            queue = listOf("不要自动发送").encodeQueue(), pinned = true, customTitle = "标题"))
        dao.put(Message(chat = "c", seq = 1, role = USER, pictures = name, body = "内容"))
        dao.record(Usage("request", "c", "local", "chat", 42))
        val bytes = ByteArrayOutputStream()
        backup.export(options, bytes)
        dao.clearMemories()
        dao.clearProviders()
        dao.put(old)
        dao.restoreOptions(Options())
        dao.put(dao.chat("c")!!.copy(draft = "old draft"))
        return bytes.toByteArray()
    }

    private fun unchanged() {
        assertEquals("previous", Vault.open(dao.provider("old")!!))
        assertEquals("old draft", dao.chat("c")!!.draft)
        assertEquals(Options(), runBlocking { dao.options().first() })
        assertTrue(photos.file(name).exists())
        assertEquals(1, photos.file(name).parentFile!!.list()!!.size)
        assertTrue(scratch.list()!!.isEmpty())
    }

    @After fun cleanup() {
        db.close()
        root.deleteRecursively()
    }

    @Test fun pagedHistoryAboveLegacyLimitCanBeCancelledAndRestoredWithAttachmentsAndSearch() {
        val text = "长".repeat(100_000)
        val zip = File(root, "large.zip")
        db.runInTransaction {
            dao.put(Assistant("main"))
            dao.put(Chat("c", "main", draft = "迁移前", pictures = name))
            for (i in 1L..60L) {
                dao.put(Message("m$i", "c", i * 3, BOT, body = "正文标记$i",
                    thought = "$i$text", pictures = if (i == 60L) name else ""))
            }
            repeat(1051) { dao.record(Usage("u$it", "c", "model", "chat", it.toLong())) }
        }
        backup.export(options) { zip.outputStream() }
        assertTrue(scratch.list()!!.isEmpty())
        java.util.zip.ZipFile(zip).use { archive ->
            val pages = archive.entries().asSequence().filter { it.name.startsWith("history/") }.toList()
            assertTrue(pages.sumOf { it.size } > 16L * 1024 * 1024)
            assertTrue(pages.all { it.size in 1..4L * 1024 * 1024 })
            val manifest = archive.getInputStream(archive.getEntry("manifest.json")).bufferedReader().use { it.readText() }
            assertTrue("\"version\":15" in manifest && "\"pages\":${pages.size}" in manifest)
            android.util.Log.i("NyxBackup", "pages=${pages.size} bytes=${pages.sumOf { it.size }} zip=${zip.length()}")
        }
        dao.clearChats()
        dao.clearUsage()
        dao.put(Chat("old", "main", draft = "原草稿"))
        fun inspect() = zip.inputStream().use { backup.prepare(it) }
        inspect().use { pending ->
            assertTrue("60 条消息" in pending.summary)
            assertNull(dao.chat("c"))
            assertEquals("原草稿", dao.chat("old")!!.draft)
        }
        assertTrue(scratch.list()!!.isEmpty())
        assertEquals("原草稿", dao.chat("old")!!.draft)
        inspect().use { it.restore() }
        assertTrue(scratch.list()!!.isEmpty())
        assertNull(dao.chat("old"))
        val restored = dao.chat("c")!!
        assertEquals("迁移前", restored.draft)
        assertNotEquals(name, restored.pictures)
        assertTrue(photos.file(restored.pictures).isFile)
        assertEquals(restored.pictures, dao.message("m60")!!.pictures)
        for (i in 1L..60L) {
            val row = dao.message("m$i")!!
            assertEquals(3 * i, row.seq)
            assertEquals("$i$text", row.thought)
        }
        assertEquals((0..1050).map { "u$it" }, dao.allUsage().map { it.request })
        assertTrue(runBlocking { dao.search("正文标记60", "main").first() }.isNotEmpty())
    }

    @Test fun crossPageConflictsRejectedBeforeConfirmationAndLateWriteRollsBack() {
        val chat = Chat("c", "main", draft = "新草稿")
        val row = Message("first", "c", 1, BOT, "第一条")
        val usage = Usage("u", "c", "model", "chat", 15)
        val header = Snapshot(options, emptyList(), emptyList(), listOf(Assistant("main")), listOf(chat),
            emptyList(), emptyList())
        val first = BackupPage(listOf(row), listOf(usage))
        fun pack(last: BackupPage) = ByteArrayOutputStream().also { out ->
            Archive.write({ error("unexpected attachment") }, out) { it(header, sequenceOf(first, last)) }
        }.toByteArray()
        dao.put(chat.copy(draft = "原草稿"))
        val second = row.copy(id = "second", seq = 2)
        for (last in listOf(BackupPage(listOf(second.copy(id = row.id)), emptyList()),
            BackupPage(listOf(second.copy(seq = row.seq)), emptyList()), BackupPage(emptyList(), listOf(usage)))) {
            val invalid = pack(last)
            assertThrows(Problem::class.java) { backup.prepare(invalid.inputStream()).use { fail("accepted duplicates") } }
            assertTrue(scratch.list()!!.isEmpty())
            assertEquals("原草稿", dao.chat("c")!!.draft)
        }
        val valid = pack(BackupPage(listOf(second), emptyList()))
        val lost = backup.prepare(valid.inputStream())
        assertTrue(scratch.listFiles()!!.single { it.extension == "db" }.delete())
        assertThrows(Problem::class.java) { lost.restore() }
        assertTrue(scratch.list()!!.isEmpty())
        assertEquals("原草稿", dao.chat("c")!!.draft)
        val pending = backup.prepare(valid.inputStream())
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_second BEFORE INSERT ON Message WHEN NEW.id='second' BEGIN SELECT RAISE(ABORT, 'late failure'); END")
        assertTrue(runCatching { pending.restore() }.isFailure)
        assertTrue(scratch.list()!!.isEmpty())
        assertEquals("原草稿", dao.chat("c")!!.draft)
        assertNull(dao.message(row.id))
        assertTrue(dao.allUsage().isEmpty())
    }

    @Test fun exportCannotTruncateDocumentWhenLaterAttachmentIsMissing() {
        dao.put(Assistant("main"))
        dao.put(Chat("c", "main", pictures = name))
        dao.put(Message("m", "c", 1, USER, pictures = uid() + ".jpg"))
        val target = File(root, "old.zip").apply { writeText("原文件") }
        assertThrows(Problem::class.java) { backup.export(options) { target.outputStream() } }
        assertEquals("原文件", target.readText())
        assertTrue(scratch.list()!!.isEmpty())
    }

    @Test fun legacyNegativeWindowRepairedBeforeExport() {
        dao.put(original)
        dao.put(Assistant("main"))
        val bad = Model("m", original.id, "legacy", window = -1, alias = "保留别名")
        val good = Model("g", original.id, "configured", window = 16384)
        dao.put(bad)
        dao.put(good)
        val engine = Engine(db, OpenAI(photos::file), photos, { fail(it) }, {})
        runBlocking { kotlinx.coroutines.withTimeout(8000) { engine.ready.first { it } } }
        val bytes = ByteArrayOutputStream()
        backup.export(options, bytes)
        backup.prepare(bytes.toByteArray().inputStream()).use { it.restore() }
        assertEquals(bad.copy(window = 0), dao.model("m"))
        assertEquals(good, dao.model("g"))
        assertEquals("m", runBlocking { dao.options().first() }?.global)
    }

    @Test fun openHistoryReceivesRestoredContentEvenWithIdenticalKeys() = runBlocking {
        val bytes = fixture()
        val original = dao.history("c").single()
        dao.put(original.copy(body = "覆盖前"))
        val before = dao.historyVersion("c")!!
        var observed = false
        val restored = kotlinx.coroutines.withTimeout(10000) {
            db.watchFrame("c").first { frame ->
                val rows = frame.recent
                if (!observed) {
                    assertEquals("覆盖前", rows.single().body)
                    observed = true
                    backup.prepare(bytes.inputStream()).use { it.restore() }
                    false
                } else rows.single().body == original.body
            }.recent
        }
        assertNotEquals(before.epoch, dao.historyVersion("c")!!.epoch)
        assertEquals(original.id, restored.single().id)
        assertNotEquals(original.pictures, restored.single().pictures)
        assertEquals(dao.history("c"), restored)
    }

    @Test fun restoreRevokesGrantsButRetainsThisDevicesAreas() {
        val bytes = fixture()
        val area = WorkArea(title = "本机文稿")
        dao.addArea(area)
        dao.bind("main", area.id)
        dao.saveGrant(dao.grant("main")!!.change(FileTool.DELETE, true, true))
        dao.chooseDirectory(dao.chat("c")!!, area.id, "top")
        val alternate = WorkArea(title = "其他工作区")
        dao.addArea(alternate)
        dao.bind("main", alternate.id)
        assertNull(dao.directory("c"))
        assertFalse(dao.grant("main")!!.allows(FileTool.DELETE))
        dao.chooseDirectory(dao.chat("c")!!, alternate.id, "folder")
        backup.prepare(bytes.inputStream()).use { it.restore() }
        assertNotNull(dao.chat("c"))
        assertNull(dao.directory("c"))
        assertNull(dao.grant("main"))
        assertEquals(area, dao.area(area.id))
        assertEquals(alternate, dao.area(alternate.id))
    }

    @Test fun oauthGrantsAreLocalAndRevokeOnRestore() {
        val config = McpServer("account", "https://tools.example/mcp")
        dao.put(Assistant("main").servers(listOf(config)))
        val store = McpAccounts(db, OpenAI(photos::file))
        val linked = store.connect("main", config, McpTokens("https://auth.example", "https://auth.example/token",
            "client", config.url, "read", "test-access-credential", "test-refresh-credential", null, 0))
        val tool = McpTool("test", "test", kotlinx.serialization.json.buildJsonObject {}, true, false)
        dao.put(Assistant("main").servers(listOf(linked.copy(tools = listOf(tool)))))
        val out = ByteArrayOutputStream()
        backup.export(options, out)
        val bytes = out.toByteArray()
        java.util.zip.ZipInputStream(bytes.inputStream()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                if (entry.name.endsWith(".json")) {
                    val json = input.readBytes().decodeToString()
                    assertFalse("test-refresh-credential" in json || "test-access-credential" in json || linked.loginId!! in json)
                }
            }
        }
        backup.prepare(bytes.inputStream()).use { it.restore() }
        assertNull(dao.login(linked.loginId!!, "main"))
        val restored = dao.assistant("main")!!.servers().single()
        assertFalse(restored.enabled)
        assertNull(restored.loginId)
        assertFalse(restored.tools.single().enabled)
        assertTrue(restored.tools.single().approve)
    }

    @Test fun chatGptRestoreDropsEvenExistingGrantAndDisablesProvider() {
        val p = original.switchTo(Protocol.CHATGPT)
        fixture(p)
        dao.removeProvider(old.id)
        dao.put(p)
        val sealed = Vault.seal("private-account-id", "chatgpt:${p.id}")
        dao.saveChatGpt(ChatGptLogin(p.id, sealed))
        val out = ByteArrayOutputStream()
        backup.export(options, out)
        val bytes = out.toByteArray()
        java.util.zip.ZipInputStream(bytes.inputStream()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                if (entry.name.endsWith(".json")) {
                    val json = input.readBytes().decodeToString()
                    assertFalse(sealed in json || "private-account-id" in json || "urn:uuid:" in json)
                }
            }
        }
        backup.prepare(bytes.inputStream()).use { it.restore() }
        assertNull(dao.chatGptLogin(p.id))
        assertEquals(p.copy(enabled = false), dao.provider(p.id))
        assertEquals(p.id, dao.model("m")!!.provider)
    }

    @Test fun vertexBackupKeepsModelsButRequiresFreshCredential() {
        val imported = sampleVertexCredential().byteInputStream().use { it.readServiceAccount(original.id) }
        val p = VertexForm(imported.project, "us-central1", imported)
            .configure(original.switchTo(Protocol.VERTEX), false)
        val bytes = fixture(p)
        java.util.zip.ZipInputStream(bytes.inputStream()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                if (entry.name.endsWith(".json")) {
                    val text = input.readBytes().decodeToString()
                    assertFalse("PRIVATE KEY" in text || imported.email in text || imported.encrypted in text)
                }
            }
        }
        backup.prepare(bytes.inputStream()).use { it.restore() }
        assertEquals(p.copy(enabled = false, encryptedKey = ""), dao.provider(p.id))
        assertEquals(p.id, dao.model("m")!!.provider)
    }

    @Test fun transferFixture() {
        val mode = InstrumentationRegistry.getArguments().getString("transfer")
        val paged = mode == "write-paged" || mode == "read-paged"
        val file = File(app.getExternalFilesDir(null), if (paged) "nyx-test-transfer-paged.zip" else "nyx-test-transfer.zip")
        val base = "http://127.0.0.1:38097/custom/v1"
        val bytes = when (mode) {
            "write", "write-paged" -> {
                if (paged) {
                    dao.put(Chat("long", "main", draft = "第二份草稿"))
                    val text = "长".repeat(100_000)
                    db.runInTransaction {
                        for (i in 1L..60L) dao.put(Message("part$i", "long", i * 2, BOT, body = "回复$i",
                            thought = "$i$text", pictures = if (i == 60L) name else ""))
                    }
                }
                file.writeBytes(fixture(original.copy(base = base)))
                return
            }
            "read", "read-paged" -> file.readBytes()
            else -> fixture(original.copy(base = base))
        }
        LocalModel(38097).use { local ->
            backup.prepare(bytes.inputStream()).use { it.restore() }
            assertEquals(options, runBlocking { dao.options().first() })
            val p = dao.provider("p")!!
            assertEquals(local.base, p.base)
            assertEquals("草稿", dao.chat("c")!!.draft)
            val message = dao.history("c").single()
            assertTrue(photos.file(message.pictures).length() > 0)
            if (paged) {
                assertEquals("第二份草稿", dao.chat("long")!!.draft)
                assertEquals(message.pictures, dao.message("part60")!!.pictures)
                val text = "长".repeat(100_000)
                for (i in 1L..60L) assertEquals("$i$text", dao.message("part$i")!!.thought)
                assertEquals(42L, dao.allUsage().single().tokens)
                assertTrue(scratch.list()!!.isEmpty())
            }
            runBlocking {
                OpenAI(photos::file).complete(Target(dao.model("m")!!, p), Vault.open(p),
                    listOf(message.line()), true).toList()
            }
            assertTrue(local.receivedTestKey)
            assertTrue(local.requests.single().contains("image_url"))
        }
    }

    @Test fun toolsAndSkillsRestoreWithReencryptedHeadersAndApproval() {
        val raw = """{"X-Test":"fake-test"}"""
        val tool = McpTool("sample", "test", kotlinx.serialization.json.buildJsonObject {}, enabled = true, approve = false)
        val server = McpServer("local", "https://example.org/mcp", headers = raw, tools = listOf(tool)).credentials(false)
        val pack = SkillPack.author().copy(enabled = true)
        dao.put(Assistant("main").withTools(setOf(LocalTool.TIME)).skills(listOf(pack)).servers(listOf(server)))
        val out = ByteArrayOutputStream()
        backup.export(options, out)
        backup.prepare(out.toByteArray().inputStream()).use { it.restore() }
        val owner = dao.assistant("main")!!
        assertEquals(pack, owner.skills().single())
        assertEquals(setOf(LocalTool.TIME), owner.localTools())
        val restored = owner.servers().single()
        assertNotEquals(raw, restored.headers)
        assertNotEquals(server.headers, restored.headers)
        assertTrue(restored.tools.single().approve)
        assertEquals(raw, restored.credentials(true).headers)
    }

    @Test fun audioPrivateCopyAndTextSurviveSweepAndRestore() {
        val original = File(File(app.cacheDir, "camera").apply { mkdirs() }, uid() + ".wav")
        val bytes = java.nio.ByteBuffer.allocate(1644).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(1636); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(1); putShort(1); putInt(8000); putInt(16000); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(1600)
        }.array()
        original.writeBytes(bytes)
        val media = try {
            val uri = androidx.core.content.FileProvider.getUriForFile(app, app.packageName + ".capture", original)
            photos.importMedia(uri)
        } finally { original.delete() }
        dao.put(Assistant("main"))
        dao.put(Chat("mixed","main", pasted = "草稿附件", media = media))
        dao.put(Message(chat = "mixed", seq = 1, role = USER, media = media, pasted = "正文附件"))
        photos.sweep(dao.attachments())
        assertArrayEquals(bytes, photos.file(media).readBytes())
        val out = ByteArrayOutputStream()
        backup.export(options.copy(pasteLimit = 1555), out)
        backup.prepare(out.toByteArray().inputStream()).use { it.restore() }
        val chat = dao.chat("mixed")!!
        val msg = dao.history("mixed").single()
        assertNotEquals(media, msg.media)
        assertEquals(chat.media, msg.media)
        assertEquals("草稿附件", chat.pasted)
        assertEquals("正文附件", msg.pasted)
        assertEquals(msg.id, runBlocking { dao.search("文附件", null).first().single().id })
        assertTrue(msg.media!!.endsWith(".wav"))
        assertArrayEquals(bytes, photos.file(msg.media!!).readBytes())
        assertEquals(1555, runBlocking { dao.options().first()!!.pasteLimit })
    }

    @Test fun portraitIsKeptBySweepAndRestoredUnderFreshName() {
        LocalModel().use { server ->
            server.jpeg = photos.file(name).readBytes()
            val portrait = runBlocking { photos.portrait(OpenAI(photos::file), server.base + "/portrait") }
            assertFalse(server.receivedTestKey)
            dao.put(Assistant("main", portrait = portrait, wallpaper = name, opacity = 45, imageModel = "im2", drawing = true, memory = "private", autoMemory = true))
            dao.put(Chat("memory-c","main"))
            dao.put(Message(chat = "memory-c", seq = 1, role = BOT, body = "text", pendingLibrary = "main"))
            photos.sweep(dao.attachments())
            assertTrue(photos.file(portrait).exists())
            val out = ByteArrayOutputStream()
            backup.export(options.copy(memoryModel = "mm", imageModel = "im1", myPortrait = name,
                fontFace = "local", navigation = "left", bubbleOpacity = 65, splitParagraphs = true), out)
            backup.prepare(out.toByteArray().inputStream()).use { it.restore() }
            val restored = dao.assistant("main")!!
            assertEquals("im1", runBlocking { dao.options().first()!!.imageModel })
            val config = runBlocking { dao.options().first()!! }
            assertNull(config.fontFace)
            assertEquals("left", config.navigation)
            assertEquals(true, config.splitParagraphs)
            assertEquals(65, config.bubbleOpacity)
            assertEquals(45, restored.opacity)
            assertNotEquals(name, restored.wallpaper)
            assertEquals(config.myPortrait, restored.wallpaper)
            assertTrue(photos.file(restored.wallpaper!!).exists())
            assertEquals("im2", restored.imageModel)
            assertEquals(true, restored.drawing)
            assertNotEquals(portrait, restored.portrait)
            assertTrue(photos.file(restored.portrait!!).exists())
            assertEquals("main", dao.history("memory-c").single().pendingLibrary)
            assertEquals("mm", runBlocking { dao.options().first()!!.memoryModel })
        }
    }

    @Test fun providerHeadersAndBalanceSurviveRestoreWithoutReusingCiphertext() {
        val saved = original.copy(balancePath = "quota", balanceField = "data.0.amount", balanceUnit = "元")
            .withHeaders("""{"X-Project":"restore-private"}""")
        val bytes = fixture(saved)
        backup.prepare(bytes.inputStream()).use { it.restore() }
        val p = dao.provider(saved.id)!!
        assertNotEquals(saved.sealedHeaders, p.sealedHeaders)
        assertEquals(saved.headersText(), p.headersText())
        assertEquals("2 元", p.balanceValue("""{"data":[{"amount":2}]}"""))
        assertEquals("fake-migration-test", Vault.open(p))
    }

    @Test fun changedImageNumbersSurviveBackupWithoutRewritingTheQuestion() {
        val second = photos.save(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
        val prompt = "重绘".withReferences(listOf(ImageUse(1, "主体")))
        dao.put(Assistant("main", drawing = true))
        dao.put(Chat("photos", "main", draft = prompt, queue = listOf(prompt).encodeQueue()))
        dao.put(Message("image", "photos", 1, BOT, pictures = "$name,$second"))
        dao.put(Message("question", "photos", 2, USER, body = prompt))
        val storage = AttachmentStorage(db, photos)
        storage.clean(storage.list().filter { it.name == name })
        val zip = ByteArrayOutputStream()
        backup.export(options, zip)
        dao.clearChats()
        backup.prepare(zip.toByteArray().inputStream()).use { it.restore() }
        val chat = dao.chat("photos")!!
        assertTrue(chat.draft.needsImageReview())
        assertTrue(chat.queued().single().needsImageReview())
        val message = dao.message("question")!!
        assertEquals(prompt, message.body)
        assertEquals(true, message.imageReview)
        val image = dao.message("image")!!
        assertNotEquals(second, image.pictures)
        assertTrue(photos.file(image.pictures).isFile)
        assertTrue(chat.rewind(message, listOf(image)).draft.needsImageReview())
    }

    @Test fun webServicePairAndEncryptedKeysSurviveZip() {
        val saved = WebAccess(WebService.METASO)
        val search = saved.editKey(saved, "meta-test", false)
        val fetch = WebAccess(WebService.TINYFETCH)
        val read = fetch.editKey(fetch, "tiny-test", false)
        val config = WebConfig(search, read, 7)
        val out = ByteArrayOutputStream()
        dao.put(Assistant("main"))
        backup.export(options.copy(web = kotlinx.serialization.json.Json.encodeToString(config)), out)
        backup.prepare(out.toByteArray().inputStream()).use { it.restore() }
        val restored = runBlocking { dao.options().first()!!.webConfig() }
        assertEquals(7, restored.count)
        assertEquals(saved.service, restored.search.service)
        assertEquals(fetch.service, restored.reader.service)
        assertEquals("meta-test", Vault.open(restored.search.secret, restored.search.binding))
        assertEquals("tiny-test", Vault.open(restored.reader.secret, restored.reader.binding))
        assertNotEquals(search.secret, restored.search.secret)
        assertTrue(runCatching { restored.search.copy(endpoint = "https://example.org").editKey(restored.search, "", false) }.exceptionOrNull() is Problem)
        assertTrue(runCatching { WebAccess(WebService.DOUBAO).editKey(restored.search, "", false) }.exceptionOrNull() is Problem)
        assertTrue(runCatching { Vault.open(restored.reader.secret, restored.search.binding) }.exceptionOrNull() is Problem)
    }

    @Test fun webKeysReencryptedAndModeOffAfterRestore() {
        val service = WebAccess(WebService.BRAVE)
        val token = Vault.seal("search-test", service.binding)
        val config = WebConfig(service.copy(secret = token))
        val out = ByteArrayOutputStream()
        dao.put(Assistant("main"))
        dao.put(Chat("w", "main", webMode = WebMode.SEARCH))
        val ref = Reference("test", "https://example.org/")
        dao.put(Message(chat = "w", seq = 1, role = BOT, sources = kotlinx.serialization.json.Json.encodeToString(listOf(ref))))
        backup.export(options.copy(web = kotlinx.serialization.json.Json.encodeToString(config)), out)
        backup.prepare(out.toByteArray().inputStream()).use { it.restore() }
        val access = runBlocking { dao.options().first()!!.webConfig().search }
        assertNotEquals(token, access.secret)
        assertNotEquals("search-test", access.secret)
        assertEquals("search-test", Vault.open(access.secret, access.binding))
        assertNull(dao.chat("w")!!.webMode)
        assertEquals(ref, dao.history("w").single().references().single())
    }

    @Test fun exportTextAndImageWithoutUnselectedThoughts() {
        val messages = listOf(Message(chat = "c", seq = 1, role = USER, pictures = name, body = "测试"),
            Message(chat = "c", seq = 2, role = BOT, thought = "hidden", body = "done"))
        val md = ByteArrayOutputStream()
        writeMarkdown(md, "test", messages, false, photos)
        val text = md.toString("UTF-8")
        assertTrue("data:image/jpeg;base64," in text && "测试" in text && "done" in text && "hidden" !in text)
        md.reset()
        writeMarkdown(md, "test", messages, true, photos)
        assertTrue("hidden" in md.toString("UTF-8"))
        val png = ByteArrayOutputStream()
        renderPng(png, "test", messages, true, photos)
        val bmp = android.graphics.BitmapFactory.decodeByteArray(png.toByteArray(), 0, png.size())
        assertEquals(960, bmp.width)
        bmp.recycle()
    }

    @Test fun pngKeepsVeryWidePhotosVisibleAfterDownsampling() {
        for (height in listOf(1, 480)) {
            val source = Bitmap.createBitmap(3488, height, Bitmap.Config.ARGB_8888)
            try {
                source.eraseColor(android.graphics.Color.RED)
                photos.file(name).outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            } finally { source.recycle() }
            val png = ByteArrayOutputStream()
            val row = Message(chat = "c", seq = 1, role = USER, pictures = name)
            renderPng(png, "test", listOf(row), false, photos)
            val result = android.graphics.BitmapFactory.decodeByteArray(png.toByteArray(), 0, png.size())
            try {
                val bottom = result.height - 25
                val top = bottom - maxOf(height / 4, 1) + 1
                fun red(x: Int, y: Int) = android.graphics.Color.green(result.getPixel(x, y)) < 30
                assertTrue(red(44, top))
                assertTrue(red(915, bottom))
                assertFalse(red(43, top))
                assertFalse(red(44, top - 1))
            } finally { result.recycle() }
        }
    }

    @Test fun restoreAndSend() {
        LocalModel().use { local ->
            val bytes = fixture(original.copy(base = local.base))
            val image = photos.file(name).readBytes()
            backup.prepare(bytes.inputStream()).use { it.restore() }
            val p = dao.provider("p")!!
            assertNull(dao.provider("old"))
            assertEquals("private note", dao.library("main").single().title)
            assertNotEquals(original.encryptedKey, p.encryptedKey)
            assertEquals("fake-migration-test", Vault.open(p))
            assertEquals(options, runBlocking { dao.options().first() })
            val chat = dao.chat("c")!!
            assertEquals("草稿", chat.draft)
            assertEquals("记忆", chat.summary)
            assertEquals(listOf("不要自动发送"), chat.queued())
            assertEquals(true, chat.pinned)
            assertEquals("abc", dao.assistant("main")!!.prompt)
            assertNotEquals(name, chat.pictures)
            assertEquals(chat.pictures, dao.history("c").single().pictures)
            assertArrayEquals(image, photos.file(chat.pictures).readBytes())
            assertFalse(photos.file(name).exists())
            assertEquals(42L, dao.allUsage().single().tokens)
            runBlocking {
                OpenAI(photos::file).complete(Target(dao.model("m")!!, p), Vault.open(p),
                    listOf(Line(USER, "test")), true).toList()
            }
            assertTrue(local.receivedTestKey)
        }
    }

    @Test fun interruptedTransactionRollsBackAllTablesAndFiles() {
        val bytes = fixture()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_insert BEFORE INSERT ON Usage BEGIN SELECT RAISE(ABORT, 'interrupted'); END")
        val pending = backup.prepare(bytes.inputStream())
        assertTrue(runCatching { pending.restore() }.isFailure)
        unchanged()
    }

    @Test fun cancelTruncationAndMissingStagedFileKeepPreviousData() {
        val bytes = fixture()
        backup.prepare(bytes.inputStream()).close()
        unchanged()
        assertTrue(runCatching { backup.prepare(bytes.copyOf(bytes.size / 2).inputStream()) }.isFailure)
        unchanged()
        val pending = backup.prepare(bytes.inputStream())
        scratch.listFiles()!!.single().delete()
        assertTrue(runCatching { pending.restore() }.isFailure)
        unchanged()
    }
}

