package io.nyxchat.android

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.Base64
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.util.zip.*

class SkillsTest {
    private val body = "---\r\nname: demo\r\ndescription: >\r\n  示例技能\r\n---\r\n说明"
    private fun zip(other: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use {
            for ((path, text) in mapOf("demo/SKILL.md" to body, other to "资料")) {
                it.putNextEntry(ZipEntry(path))
                it.write(text.toByteArray())
                it.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test fun markdownAndZipAreDisabledUntilChosen() {
        val skill = importSkill(zip("demo/references/user.md").inputStream())
        assertFalse(skill.enabled)
        assertEquals("示例技能", skill.description)
        assertEquals("资料", skill.read(buildJsonObject { put("path","references/user.md") }))
        assertEquals("说明", importSkill(body.byteInputStream()).body)
        assertEquals(listOf(skill), Assistant().skills(listOf(skill)).skills())
        assertThrows(Problem::class.java) { importSkill(zip("demo/../other.md").inputStream()) }
        assertThrows(Problem::class.java) { importSkill(zip("outside.md").inputStream()) }
        assertThrows(Problem::class.java) { SkillPack.parse("missing header") }
    }

    @Test fun onlyRequestedTextIsRead() {
        val skill = SkillPack.author().copy(body = "x".repeat(7600) + "end", files = mapOf("a" to "private"))
        assertFalse(skill.spec().description.contains("private"))
        assertEquals("end", skill.read(buildJsonObject { put("offset",7600) }))
        assertThrows(Problem::class.java) { skill.read(buildJsonObject { put("path","missing") }) }
        assertThrows(Problem::class.java) { skill.copy(files = mapOf("../outside" to "text")).validate() }
    }

    @Test fun exactPageAndUtf16Boundaries() {
        val skill = SkillPack.author().copy(body = "x".repeat(7599) + "🐈尾")
        val first = skill.excerpt(buildJsonObject {})
        assertEquals("SKILL.md", first.path)
        assertTrue(first.output.startsWith("x".repeat(7599) + "\n"))
        assertTrue("offset=7599" in first.output)
        assertEquals("🐈尾", skill.read(buildJsonObject { put("offset", 7599) }))
        for (invalid in listOf("""{"path":3}""", """{"path":""}""", """{"offset":"0"}""",
            """{"offset":-1}""", """{"offset":7600}""", """{"file":"bad"}""")) {
            assertThrows(Problem::class.java) { skill.read(Json.parseToJsonElement(invalid).jsonObject) }
        }
        assertThrows(Problem::class.java) { importSkill(zip("demo/folder/").inputStream()) }
    }

    @Test fun publicDirectoryAndNestedFilesUseSelectedRefWithoutCredentials() {
        val paths = mutableListOf<String>()
        val api = OpenAI({ error("photo") }, { Options() }, OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            assertNull(req.header("Authorization"))
            assertEquals("https://api.github.com", "${req.url.scheme}://${req.url.host}")
            assertEquals("dev", req.url.queryParameter("ref"))
            val path = req.url.encodedPath
            assertTrue(path.startsWith("/repos/alice/demo/contents/sample"))
            val rel = path.removePrefix("/repos/alice/demo/contents/sample")
            paths.add(rel)
            fun file(text: String) = """{"type":"file","encoding":"base64","content":"${Base64.getEncoder().encodeToString(text.toByteArray())}"}"""
            val json = when (rel) {
                "" -> """[{"name":"SKILL.md","type":"file"},{"name":"docs","type":"dir"}]"""
                "/SKILL.md" -> file(body)
                "/docs" -> """[{"name":"a b.txt","type":"file"}]"""
                "/docs/a%20b.txt" -> file("样本")
                else -> error(rel)
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("fixture").code(200)
                .body(json.toResponseBody()).build()
        }.build())
        val link = "https://github.com/alice/demo/tree/dev/sample"
        for (invalid in listOf("http://github.com", "https://user@github.com", "https://github.com:444", "https://example.com"))
            assertThrows(Problem::class.java) { runBlocking { api.githubSkill(link.replace("https://github.com", invalid)) } }
        assertTrue(paths.isEmpty())
        val skill = runBlocking { api.githubSkill(link) }
        assertFalse(skill.enabled)
        assertEquals(mapOf("docs/a b.txt" to "样本"), skill.files)
        assertEquals("说明", skill.body)
        assertEquals(4, paths.size)
    }
}
