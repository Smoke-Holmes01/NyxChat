package io.nyxchat.android

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MigrationTest {
    @Test fun versionSeventeenAddsWallpaperFraming() = upgrade(17)
    @Test fun versionSixteenSeedsHistoryVersions() = upgrade(16)

    @Test fun versionFifteenKeepsOriginalPictureQuestion() = upgrade(15)

    @Test fun versionOneKeepsDraftAndEncryptedProvider() = upgrade(1)
    @Test fun versionTwoKeepsSettingsAndDraft() = upgrade(2)

    @Test fun versionThreeKeepsProtocolAndSettings() = upgrade(3)

    @Test fun versionFourKeepsProtocolAndSettings() = upgrade(4)

    @Test fun versionFiveKeepsSettingsAndNewToolsOff() = upgrade(5)

    @Test fun versionFourteenStartsWithoutChatGptSessions() = upgrade(14)

    @Test fun versionThirteenStartsWithoutOAuthGrants() = upgrade(13)

    @Test fun versionTwelveStartsWithoutFileGrants() = upgrade(12)

    @Test fun versionElevenKeepsSearchAndAppearanceDefaults() = upgrade(11)

    @Test fun versionTenBuildsChineseIndex() = upgrade(10)

    @Test fun versionNinePreservesCredentials() = upgrade(9)

    @Test fun versionEightStartsWithoutAttachments() = upgrade(8)

    @Test fun versionSevenDefaultsDrawingOff() = upgrade(7)

    @Test fun versionSixPreservesToolsAndMemoryOff() = upgrade(6)

    private fun upgrade(version: Int) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val name = uid() + ".db"
        val schema = instrumentation.context.assets.open("io.nyxchat.android.NyxDatabase/$version.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        val tables = schema.getJSONArray("entities")
        try {
            app.openOrCreateDatabase(name, 0, null).use { db ->
                for (i in 0 until tables.length()) {
                    val entity = tables.getJSONObject(i)
                    fun create(obj: JSONObject) {
                        db.execSQL(obj.getString("createSql").replace("\${TABLE_NAME}", entity.getString("tableName")))
                    }
                    create(entity)
                    val indexes = entity.optJSONArray("indices") ?: continue
                    for (j in 0 until indexes.length()) create(indexes.getJSONObject(j))
                }
                db.execSQL("INSERT INTO Assistant (id,name,avatar,prompt,model,`limit`,stream) VALUES ('main','旧助手','A','prompt',NULL,0,1)")
                db.execSQL("INSERT INTO Chat (id,assistant,title,updated,model,provider,boundary,summary,through,draft,pictures,revision) VALUES ('c','main','',1,NULL,NULL,0,'',0,'旧草稿','',0)")
                db.execSQL("INSERT INTO Provider (id,name,base,chatPath,modelsPath,encryptedKey,enabled) VALUES ('p','local','https://example.com','chat','models',?,1)",
                    arrayOf(Vault.seal("test-old", "p")))
                if (version == 10) db.execSQL("INSERT INTO Message (id, chat, seq, role, body, pictures, status, error, source, pasted) VALUES ('old','c',1,'user','旧聊天内容','','done','','','长文附件')")
                if (version >= 15) db.execSQL("INSERT INTO Message (id, chat, seq, role, body, pictures, status, error, source) VALUES ('photo','c',1,'user','旧提问','old.jpg','done','','')")
                // The fixture creates the tables without the onOpen triggers that
                // normally seed this row when a message is inserted in v17.
                if (version == 17) db.execSQL("INSERT INTO HistoryVersion(chat,epoch,edits) VALUES ('c','existing',3)")
                if (version >= 2) db.execSQL("INSERT INTO Options (global,inherit,auto,threshold,background,notify,theme,slot) VALUES (NULL,0,0,65,0,1,1,0)")
                if (version >= 6) db.execSQL("UPDATE Assistant SET enabledTools='[\"TIME\"]' WHERE id='main'")
                db.version = version
            }
            val db = openNyxDatabase(app, name)
            try {
                val dao = db.store()
                assertTrue(dao.chatGptLogins().isEmpty())
                assertNull(dao.login("unused", "main"))
                if (version >= 15) {
                    val original = dao.message("photo")!!
                    assertNull(original.imageReview)
                    assertEquals("旧提问", original.body)
                    assertEquals("old.jpg", original.pictures)
                    val seed = checkNotNull(dao.historyVersion("c"))
                    if (version == 17) assertEquals(HistoryVersion("c", "existing", 3), seed)
                    assertNull(dao.assistant("main")!!.wallpaperZoom)
                    assertEquals(listOf(original), runBlocking { db.watchFrame("c").first().recent })
                    dao.saveMessage(original.copy(imageReview = true))
                    assertEquals(seed.copy(edits = seed.edits + 1), dao.historyVersion("c"))
                    assertEquals(true, runBlocking { db.watchFrame("c").first().recent.single().imageReview })
                }
                if (version == 11) {
                    dao.put(Message("new", "c", 1, USER, body = "迁移后可搜索"))
                    assertEquals("new", runBlocking { dao.search("搜索", null).first().single().id })
                }
                if (version == 10) {
                    assertEquals("old", runBlocking { dao.search("聊天", "main").first().single().id })
                    assertEquals("old", runBlocking { dao.search("文附", null).first().single().id })
                }
                assertEquals("旧草稿", dao.chat("c")!!.draft)
                assertEquals("旧助手", dao.assistant("main")!!.name)
                assertNull(dao.chat("c")!!.media)
                assertNull(dao.chat("c")!!.pasted)
                assertNull(dao.assistant("main")!!.drawing)
                assertNull(dao.assistant("main")!!.imageModel)
                assertEquals(if (version >= 6) setOf(LocalTool.TIME) else emptySet(), dao.assistant("main")!!.localTools())
                assertNull(dao.assistant("main")!!.autoMemory)
                assertNull(dao.assistant("main")!!.portrait)
                assertNull(dao.assistant("main")!!.wallpaper)
                assertNull(dao.fileAccess("main", "c"))
                val old = dao.provider("p")!!
                assertEquals("test-old", Vault.open(old))
                assertNull(old.sealedHeaders)
                assertNull(old.balancePath)
                assertEquals(Protocol.CHAT, old.protocol)
                assertEquals("chat", old.chatPath)
                dao.put(old.switchTo(Protocol.CLAUDE).copy(cacheTtl = "1h"))
                assertEquals(Protocol.CLAUDE, dao.provider("p")!!.protocol)
                assertEquals("1h", dao.provider("p")!!.cacheTtl)
                val original = runBlocking { dao.options().first() }
                if (version == 1) assertNull(original) else assertEquals(
                    Options(inherit = false, auto = false, threshold = 65, notify = true, theme = 1), original)
                assertTrue(dao.allMemories().isEmpty())
                assertTrue(dao.chat("c")!!.queued().isEmpty())
                val prefs = PreferencesStore(app, dao)
                runBlocking {
                    val next = prefs.values.first().copy(theme = 2)
                    prefs.save(next)
                    assertEquals(next, dao.options().first())
                }
            } finally {
                db.close()
            }
        } finally {
            app.deleteDatabase(name)
        }
    }
}

