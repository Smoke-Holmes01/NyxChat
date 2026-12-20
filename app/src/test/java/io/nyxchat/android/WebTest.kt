package io.nyxchat.android

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class WebTest {
    @Test fun serviceRequestsUseCorrectAuthenticationAndBodies() = runBlocking {
        for (type in WebService.entries.filterNot { it.custom }) {
            val access = WebAccess(type, type.url.ifEmpty { "https://example.org/search" })
            val query = if (type.reader) "https://example.org/page?q=query" else "query & 新"
            val request = access.request(query, 4, "test-key")
            assertFalse("test-key" in request.url.toString())
            when (type) {
                WebService.BRAVE -> assertEquals("test-key", request.header("X-Subscription-Token"))
                WebService.EXA, WebService.SERPER, WebService.TINYSEARCH, WebService.TINYFETCH -> assertEquals("test-key", request.header("X-API-Key"))
                else -> assertEquals("Bearer test-key", request.header("Authorization"))
            }
            when (type) {
                WebService.TINYSEARCH -> {
                    assertEquals("GET", request.method)
                    assertEquals(query, request.url.queryParameter("query"))
                }
                WebService.JINA -> assertEquals("https://r.jina.ai/https://example.org/page?q=query", request.url.toString())
                WebService.SEARX, WebService.BRAVE -> assertEquals(query, request.url.queryParameter("q"))
                else -> {
                    val b = Buffer()
                    request.body!!.writeTo(b)
                    val json = Json.parseToJsonElement(b.readUtf8()).jsonObject
                    val key = when (type) {
                        WebService.SERPER, WebService.LINKUP, WebService.METASO -> "q"
                        WebService.FIRECRAWL, WebService.DEEPSEEK_FETCH, WebService.KIMI_FETCH, WebService.METASO_READ -> "url"
                        WebService.TINYFETCH -> {
                            assertEquals(JsonPrimitive(query), json.array("urls")!!.single())
                            continue
                        }
                        WebService.DOUBAO_FETCH -> "Url"
                        WebService.DOUBAO -> "Query"
                        WebService.KIMI, WebService.KIMI_PRO -> "text_query"
                        WebService.ZHIPU -> "search_query"
                        else -> "query"
                    }
                    assertEquals(query, json.string(key))
                }
            }
        }
    }

    @Test fun adaptersNormalizeSearchAndReaderShapes() = runBlocking {
        val row = """{"title":"t","url":"https://example.org/","content":"quote"}"""
        for (type in WebService.entries.filterNot { it.custom }) {
            val json = when (type) {
                WebService.DEEPSEEK -> """{"results":[$row]}""".replace("content", "summary")
                WebService.KIMI -> """{"search_results":[$row]}""".replace("content", "snippet")
                WebService.KIMI_PRO -> """{"search_results":[{"title":"t","url":"https://example.org/","snippet":"fallback","chunks":[{"text":"quote"}]}]}"""
                WebService.METASO -> """{"webpages":[$row]}""".replace("content", "snippet").replace("url", "link")
                WebService.DOUBAO -> """{"Result":{"WebResults":[{"Title":"t","Url":"https://example.org/","Summary":"quote","Snippet":"fallback"}]}}"""
                WebService.DOUBAO_FETCH -> """{"Result":{"Data":{"StatusCode":200,"Title":"t","ContentText":"quote"}}}"""
                WebService.KIMI_FETCH, WebService.METASO_READ -> row.replace("content", "markdown")
                WebService.DEEPSEEK_FETCH -> row
                WebService.TINYFETCH -> """{"results":[$row]}""".replace("content","text")
                WebService.TINYSEARCH -> """{"results":[$row]}""".replace("content","snippet")
                WebService.BRAVE -> """{"web":{"results":[$row]}}""".replace("content","description")
                WebService.BOCHA -> """{"data":{"webPages":{"value":[$row]}}}""".replace("content","summary")
                WebService.ZHIPU -> """{"search_result":[$row]}""".replace("url","link")
                WebService.SERPER -> """{"organic":[$row]}""".replace("url","link").replace("content","snippet")
                WebService.FIRECRAWL -> """{"data":{"markdown":"quote","metadata":{"title":"t"}}}"""
                WebService.JINA -> """{"data":$row}"""
                WebService.EXA -> """{"results":[$row]}""".replace("content","text")
                WebService.PERPLEXITY -> """{"results":[$row]}""".replace("content","snippet")
                WebService.LINKUP -> """{"results":[$row]}""".replace("title","name")
                else -> """{"results":[$row]}"""
            }
            val result = WebAccess(type).parse("https://example.org/", 2, json)
            assertEquals(type.name, Reference("t", "https://example.org/", "quote"), result.single().ref)
        }
    }

    @Test fun modelSearchPresetsUseVerifiedProtocolAndSources() {
        val lines = listOf(Line(USER, "question"))
        fun body(provider: Provider, mode: WebMode?): JsonObject {
            val buffer = Buffer()
            ChatBody("example", lines, true, null, provider, mode) { error("no images") }.writeTo(buffer)
            return Json.parseToJsonElement(buffer.readUtf8()).jsonObject
        }
        assertEquals("https://api.x.ai/v1/responses", grokWeb.chatUrl("example", true).toString())
        assertNull(body(grokWeb, null)["tools"])
        val native = body(grokWeb, WebMode.NATIVE)
        assertEquals("web_search", native.array("tools")!!.single().jsonObject.string("type"))
        assertNull(native["include"])
        val azure = azureWeb.copy(base = "https://sample.openai.azure.com/openai/v1")
        val request = azure.authorize(azure.chatUrl("example", true), "test").build()
        assertEquals("test", request.header("api-key"))
        assertNull(request.header("Authorization"))
        assertNotNull(body(azure, WebMode.NATIVE)["include"])
        val spoof = azure.copy(base = "https://sample.openai.azure.com.fake.test/openai/v1")
        assertNull(spoof.authorize(spoof.chatUrl("test", false), "test").build().header("api-key"))
        val response = """{"type":"response.completed","response":{"output":[],"citations":["https://one.test","file:///tmp/x",{"url":"https://two.test"}]}}"""
        assertEquals(listOf("https://one.test/", "https://two.test/"),
            Events(Protocol.RESPONSES, true).decode(response).first.sources.map { it.url })
    }

    @Test fun providerLimitsChunksAndErrors() {
        fun body(type: WebService, query: String = "q"): JsonObject {
            val request = runBlocking { WebAccess(type).request(query, 4, "test") }
            val buf = Buffer()
            request.body!!.writeTo(buf)
            return Json.parseToJsonElement(buf.readUtf8()).jsonObject
        }
        assertEquals("webpage", body(WebService.METASO).string("scope"))
        assertEquals("4", body(WebService.METASO).string("size"))
        assertEquals("4", body(WebService.DEEPSEEK).string("count"))
        assertEquals("4", body(WebService.KIMI_PRO).string("limit"))
        assertEquals("web", body(WebService.DOUBAO).string("SearchType"))
        assertEquals("4", body(WebService.DOUBAO).string("Count"))
        assertEquals("true", body(WebService.DOUBAO).obj("Filter")!!.string("NeedUrl"))
        assertThrows(Problem::class.java) { body(WebService.DOUBAO, "a".repeat(101)) }
        val chunks = """{"search_results":[{"url":"https://example.org","chunks":[{"text":"a"},{"text":"b"}]},{"url":"https://two.test","snippet":"fallback"}]}"""
        assertEquals(listOf("a\nb", "fallback"), runBlocking { WebAccess(WebService.KIMI_PRO).parse("q", 2, chunks).map { it.content } })
        for ((type, raw) in listOf(
            WebService.DOUBAO_FETCH to """{"Result":{"Data":{"StatusCode":404,"ContentText":"failure"}}}""",
            WebService.TINYFETCH to """{"results":[],"errors":[{"error":"not found"}]}""",
            WebService.KIMI_FETCH to """{"error":"invalid"}""",
            WebService.METASO_READ to """{"markdown":" "}""",
            WebService.DEEPSEEK_FETCH to """{"error":{"message":"bad request"}}"""
        )) assertThrows(Problem::class.java) { runBlocking { WebAccess(type).parse("https://example.org", 5, raw) } }
    }

    @Test fun limitsDeduplicatesAndRejectsNonWebLinks() {
        val items = listOf("file:///test", "javascript:alert(1)", "https://user:pass@example.org",
            "https://one.test", "https://one.test/", "https://two.test", "https://three.test")
        val body = buildJsonObject {
            putJsonArray("results") {
                for (address in items) addJsonObject { put("url", address); put("content", "x".repeat(2000)) }
            }
        }
        val access = WebAccess(WebService.TAVILY)
        val found = runBlocking { access.parse("text", 2, body.toString()) }
        assertEquals(listOf("https://one.test/","https://two.test/"), found.map { it.ref.url })
        assertTrue(found.all { it.content.length == 1600 && it.ref.text.length == 1200 })
        assertThrows(Problem::class.java) { runBlocking { access.parse("text", 2, """{"results":[]}""") } }
        assertThrows(Problem::class.java) { access.copy(endpoint = "https://example.org?key=abc").validate() }
        assertThrows(Problem::class.java) { access.copy(endpoint = "http://example.org").validate() }
    }

    @Test fun explicitModeIsRequiredAndAuxiliaryCallsStayOffline() {
        val lines = listOf(Line(USER, "hello"))
        for (p in Protocol.entries) {
            val raw = Provider().switchTo(p).withTestProject().encodeChat("model", lines, true, null) { "" }
            assertFalse("tools" in raw.withWeb(p, null))
            assertFalse("tools" in raw.withWeb(p, WebMode.SEARCH))
            if (p == Protocol.CHAT) {
                assertThrows(Problem::class.java) { raw.withWeb(p, WebMode.NATIVE) }
            } else {
                val search = raw.withWeb(p, WebMode.NATIVE).toString()
                val read = raw.withWeb(p, WebMode.URL).toString()
                assertTrue(if (p.geminiFormat) "googleSearch" in search else "web_search" in search)
                assertTrue(listOf("web_fetch", "urlContext", "web_search").any { it in read })
            }
        }
        assertEquals("https://example.org/test?a=1&b=2",
            WebMode.READ.query("概括 https://example.org/test?a=1&b=2。", Protocol.CHAT))
        assertThrows(Problem::class.java) { WebMode.URL.query("no url", Protocol.GEMINI) }
        assertThrows(Problem::class.java) { WebMode.SEARCH.query("q".repeat(2001), Protocol.CHAT) }
    }

    @Test fun linksKeepBalancedBracketsAndDiscardSurroundingMarkdown() {
        fun url(text: String) = WebMode.READ.query(text, Protocol.CHAT)
        assertEquals("https://example.org/wiki/Tree_(data)", url("阅读 [正文](https://example.org/wiki/Tree_(data))。"))
        assertEquals("https://example.org/a(b)?x=2", url("《https://example.org/a(b)?x=2》再看 https://other.test"))
        assertEquals("https://example.org/", url("「https://example.org」不要发后文"))
        assertEquals("https://[::1]/", url("https://[::1]"))
        assertThrows(Problem::class.java) { url("https://user:p@example.org/") }
    }

    @Test fun subsequentAnnotationsEnrichTheOriginalEntryWithoutMovingItsNumber() {
        val refs = linkedMapOf<String, Reference>()
        repeat(32) { refs.includeSource(reference("https://test.org/$it", null)!!) }
        refs.includeSource(reference("https://test.org/0", "原文", "摘要")!!)
        refs.includeSource(reference("https://test.org/0", null, "摘要连续内容")!!)
        assertEquals(30, refs.size)
        assertEquals(Reference("原文", "https://test.org/0", "摘要连续内容"), refs.values.first())
        val raw = """{"output":[{"action":{"sources":[{"url":"https://test.org/0"}]}},{"content":[{"annotations":[null,{"url":"https://test.org/0","title":"标题","cited_text":"引用"}]}]}]}"""
        assertEquals(Reference("标题","https://test.org/0","引用"), Protocol.RESPONSES.references(Json.parseToJsonElement(raw).jsonObject).single())
    }

    @Test fun nativeEventsAttachSourcesWithoutDuplicatingText() {
        val inputs = mapOf(
            Protocol.CLAUDE to """{"type":"content_block_delta","delta":{"type":"citations_delta","citation":{"title":"sample","url":"https://example.org"}}}""",
            Protocol.RESPONSES to """{"type":"response.output_text.annotation.added","annotation":{"type":"url_citation","title":"sample","url":"https://example.org"}}""",
            Protocol.GEMINI to """{"candidates":[{"groundingMetadata":{"groundingChunks":[{"web":{"title":"sample","uri":"https://example.org"}}]}}]}""",
            Protocol.CHAT to """{"choices":[{"delta":{"annotations":[{"url_citation":{"title":"sample","url":"https://example.org"}}]}}]}""",
        )
        for ((p, data) in inputs) {
            val delta = Events(p, true).decode(data).first
            assertEquals(Reference("sample","https://example.org/"), delta.sources.single())
            assertTrue(delta.text.isEmpty())
        }
    }
}
