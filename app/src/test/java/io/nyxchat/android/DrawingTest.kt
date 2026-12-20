package io.nyxchat.android

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DrawingTest {
    @Test fun reviewMarkerFitsAFullQueueAndReadsOlderDrafts() {
        val image = listOf(ImageUse(2, "主体"))
        val prompt = "重画".withReferences(image)
        val legacy = prompt.replace("改图参考（按顺序）", "改图参考（图片已变化，请重新核对）")
        assertTrue(legacy.needsImageReview())
        assertEquals(prompt.drawingDraft(), legacy.drawingDraft())
        val full = List(5) { prompt.padEnd(20000, '字') }
        val chat = Chat(assistant = "main", queue = full.encodeQueue())
        val marked = chat.copy(queue = chat.reviewQueuedImages(2)).queued()
        assertEquals(5, marked.size)
        assertTrue(marked.all { it.length == 20000 && it.needsImageReview() && it.drawingDraft().second == image })
    }

    private val question = Message(chat = "a", role = USER, seq = 3, body = "图 2 作背景，图 1 作主体")
    private val reply = Message(chat = "a", role = BOT, seq = 2, pictures = "a.jpg,b.jpg")
    private val catalog = listOf(reply).numberImages()
    private fun plan(ids: String, text: String = question.body) =
        Json.parseToJsonElement("""{"prompt":"日落","references":[$ids],"purposes":["背景","主体"]}""")
            .jsonObject.drawing(catalog, question.copy(body = text), "mock")

    @Test fun orderMatchesUserAndGeneratedFilesStayOutOfChatRequest() {
        assertEquals(listOf("b.jpg", "a.jpg"), plan("2,1").refs.map { it.first.file })
        assertTrue(reply.line().images.isEmpty())
        assertEquals(2, reply.copy(role = USER).line().images.size)
    }

    @Test fun badOrAmbiguousReferencesRequireClarification() {
        for (ids in listOf("0,1", "1,2", "2,2", "4,1", "2", "true,1")) {
            assertEquals(CLARIFY_DRAW, assertThrows(Problem::class.java) { plan(ids) }.detail)
        }
        assertThrows(Problem::class.java) { plan("2,1", "把它们合在一起") }
    }

    @Test fun composerDraftKeepsUserPurposesWhenTheModelRewordsThem() {
        val uses = listOf(ImageUse(2, "人物服饰"), ImageUse(1, "保留光影"))
        val draft = "合成海报".withReferences(uses)
        assertEquals("合成海报" to uses, draft.drawingDraft())
        assertEquals(draft, draft.changedImages(3))
        assertTrue(draft.changedImages(2).needsImageReview())
        assertEquals(draft.drawingDraft(), draft.changedImages(1).drawingDraft())
        assertThrows(Problem::class.java) { plan("2,1", draft.changedImages(1)) }
        val justImages = "".withReferences(uses)
        assertEquals("继续补充" to uses, (justImages + "继续补充").drawingDraft())
        assertEquals(uses.map { it.purpose }, plan("2,1", draft).refs.map { it.second })
        assertThrows(Problem::class.java) { plan("1,2", draft) }
        assertThrows(Problem::class.java) { plan("2,1", "图 1 在前".withReferences(uses)) }
        assertThrows(Problem::class.java) { "".withReferences(uses + uses) }
        assertThrows(Problem::class.java) { "".withReferences(listOf(ImageUse(2))) }
        assertThrows(Problem::class.java) { "".withReferences((1..7).map { ImageUse(it, "参考") }) }
        assertEquals("保留改图参考（按顺序）", "保留改图参考（按顺序）".drawingDraft().first)
    }

    @Test fun imageMentionsRequireExactOrderAcrossCommonNotations() {
        for (text in listOf("第２张图做背景，第1张图做主体", "图片 2、1", "图#2 和 #1", "按图 2、 １ 的顺序改图")) {
            assertEquals(listOf(2, 1), plan("2,1", text).refs.map { it.first.number })
            assertThrows(Problem::class.java) { plan("1,2", text) }
        }
        assertThrows(Problem::class.java) { plan("2,1", "图9999999999999999999 图2 图1") }
    }

    @Test fun imageApiUsesConfiguredPrefixAndOnlyCompatibleProtocols() {
        val model = Model(provider = "p")
        val p = Provider("p", base = "https://example.org/custom/v1")
        assertEquals("/custom/v1/images/edits", Target(model,p).imageEndpoint(true).encodedPath)
        assertEquals("/custom/v1/images/generations", Target(model,p).imageEndpoint(false).encodedPath)
        assertThrows(Problem::class.java) { Target(model, p.copy(protocol = Protocol.CLAUDE)).imageEndpoint(false) }
    }
}
