package io.nyxchat.android

import java.util.Base64
import kotlinx.serialization.json.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AttachmentTest {
    @get:Rule val folder = TemporaryFolder()
    private val long = "正文".repeat(1000)

    @Test fun pasteReplacesSelectionAndPreservesSurroundingText() {
        assertEquals(PastedDraft("前后", "已有\n\n$long"),
            splitPaste("前被选中后", "前${long}后", 2000, "已有"))
        assertEquals(PastedDraft("末", "开头" + long), splitPaste("开头末", "开头" + long + "末", 2000, null, 0 until 2))
        assertNull(splitPaste("", long, 2001, null))
        assertNull(splitPaste("", long, 0, null))
        assertNull(splitPaste(long, long + "1", 100, null))
        assertThrows(Problem::class.java) { splitPaste("", long, 2000, long.repeat(75)) }
    }

    @Test fun boundariesAndRewindPreserveInputOnlyInScope() {
        val c = Chat("a","main")
        val first = Message(chat = c.id, seq = 1, role = USER, body = "问题", pasted = long, media = "one.wav")
        val next = Message(chat = c.id, seq = 3, role = USER, body = "继续")
        val lines = c.context(Assistant(), listOf(first), next)
        assertTrue(long in lines.first().text)
        assertEquals("one.wav", lines.first().media.single())
        assertEquals(next.line(), c.copy(boundary = 1).context(Assistant(), listOf(first), next).single())
        assertEquals(long, c.rewind(first, emptyList()).pasted)
        assertEquals("one.wav", c.rewind(first, emptyList()).media)
    }

    @Test fun pickerUsesAllPicturesButOnlyAudioAndVideoThatWillBeSent() {
        val provider = Provider("p")
        val text = Target(Model(provider = "p", remote = "text", vision = false), provider)
        val chat = Chat("c", "main", provider = "old")
        val assistant = Assistant()
        val audio = Message(chat = "c", seq = 1, role = USER, media = "speech.wav")
        val answer = Message(chat = "c", seq = 2, role = BOT, body = "ok")
        val history = listOf(audio, answer)
        fun issue(c: Chat, inherit: Boolean) = ChatInputs(c, assistant, history, inherit).problem(text)
        assertTrue("音频" in issue(chat, true)!!)
        assertNull(issue(chat, false))
        assertTrue("音频" in issue(chat.copy(provider = "p"), false)!!)
        assertNull(issue(chat.copy(through = 2), true))
        assertNull(ChatInputs(chat, assistant.copy(limit = 1), history, true).problem(text))
        assertTrue("MP4" in issue(chat.copy(media = "clip.mp4"), false)!!)
        val picture = audio.copy(pictures = "photo.jpg")
        assertTrue("图片" in ChatInputs(chat.copy(boundary = 2), assistant, listOf(picture), false).problem(text)!!)
        assertTrue("图片" in issue(chat.copy(pictures = "draft.jpg"), false)!!)
    }

    @Test fun mediaFormatAndModelCapabilityAreBothRequired() {
        val p = Provider("p")
        val m = Model(provider = p.id, remote = "example")
        val wav = folder.newFile("a.wav").apply { writeText("RIFF1234WAVEdata") }
        val audio = listOf(Line(USER, "文字", media = listOf(wav.name)))
        assertThrows(Problem::class.java) { Target(m,p).checkMedia(audio) { wav } }
        val detected = parseModels("""{"data":[{"id":"sample","input_modalities":["audio","video"]}]}""").single().update(m)
        assertTrue(detected.canHear() && detected.canWatch())
        Target(detected,p).checkMedia(audio) { wav }
        assertFalse(detected.copy(audio = false).canHear())
        val video = listOf(Line(USER, "文字", media = listOf("v.mp4")))
        for (protocol in listOf(Protocol.CLAUDE, Protocol.RESPONSES, Protocol.CHAT)) {
            assertThrows(Problem::class.java) { p.switchTo(protocol).encodeChat("x", video, true, null) { "bad" } }
        }
        wav.writeText("this is not a WAV")
        assertThrows(Problem::class.java) { wav.checkMedia() }
    }

    @Test fun streamedMediaPreservesOrderAndContentLength() {
        val files = mapOf("a.wav" to "RIFF1234WAVEdata", "b.mp4" to "1234ftypisom123", "c.jpg" to "image")
            .mapValues { (key, text) -> folder.newFile(key).apply { writeText(text) } }
        fun send(protocol: Protocol, names: List<String>): String {
            val line = Line(USER, "提问", listOf("c.jpg"), media = names)
            val body = ChatBody("m", listOf(line), false, provider = Provider(protocol = protocol)) { files.getValue(it) }
            val wire = Buffer()
            body.writeTo(wire)
            assertEquals(body.contentLength(), wire.size)
            return wire.readUtf8().also { Json.parseToJsonElement(it) }
        }
        val gemini = send(Protocol.GEMINI, listOf("a.wav","b.mp4"))
        assertTrue(gemini.indexOf("audio/wav") in 0 until gemini.indexOf("video/mp4"))
        for (file in files.values) assertTrue(Base64.getEncoder().encodeToString(file.readBytes()) in gemini)
        val chat = send(Protocol.CHAT, listOf("a.wav"))
        assertTrue("input_audio" in chat && "\"format\":\"wav\"" in chat && "image_url" in chat)
    }

    @Test fun archiveRefusesInvalidMediaNamesAndOversizedText() {
        val chat = Chat("c", "main")
        fun validate(value: Chat) = Snapshot(Options(), emptyList(), emptyList(), listOf(Assistant("main")),
            listOf(value), emptyList(), emptyList()).validate()
        val file = uid() + ".mp4"
        assertEquals(setOf(file), validate(chat.copy(media = file)))
        for (name in listOf("../$file", "bogus", uid() + ".jpg", "$file,")) {
            assertThrows(Problem::class.java) { validate(chat.copy(media = name)) }
        }
        assertThrows(Problem::class.java) { validate(chat.copy(pasted = "x".repeat(150001))) }
    }
}
