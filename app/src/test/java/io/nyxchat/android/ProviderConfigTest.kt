package io.nyxchat.android

import org.junit.Assert.*
import org.junit.Test

class ProviderConfigTest {
    @Test fun nyxCatalogRetainsOpaqueModelsAndSeparatesPickerRoles() {
        val base = Model(provider = "nyxai-1-2", remote = "opaque", alias = "展示名")
        val image = base.withNyxCapabilities("gemini-3.1-flash-image")
        val other = base.withNyxCapabilities("text-embedding-3-small")
        val chat = base.withNyxCapabilities("gpt-4o")
        val catalog = listOf(image, other, chat)
        assertEquals("opaque", image.remote)
        assertEquals(listOf(chat), catalog.filter { it.chatCandidate() })
        assertEquals(listOf(image), catalog.filter { it.drawingCandidate() })
        assertTrue(base.copy(provider = "custom").drawingCandidate())
    }

    @Test fun conversationPickerRejectsGenerationAndUtilityModels() {
        val base = Model(provider = "custom")
        for (id in listOf("gemini-3.1-flash-image", "gpt-image-1", "fal/flux.1",
            "text-embedding-3-small", "bge-reranker-v2", "whisper-1", "gpt-4o-mini-tts", "veo-3")) {
            assertFalse(id, base.copy(remote = id).chatCandidate())
        }
        val stale = base.copy(provider = "nyxai-1-2", remote = "opaque", alias = "gemini-3.1-flash-image", kind = ModelKind.CHAT)
        assertFalse(stale.chatCandidate())
        assertTrue(stale.copy(provider = "custom").chatCandidate())
        assertTrue(base.copy(remote = "gemini-4-hydrogen-low").chatCandidate())
        assertTrue(base.copy(remote = "qwen-vl-plus").chatCandidate())
    }

    @Test fun exportedFieldsAreExplicitAndDoNotContainCredentials() {
        val provider = Provider("private-id", "示例", protocol = Protocol.RESPONSES, chatPath = "responses",
            encryptedKey = "test-key-never-share", sealedHeaders = "project-secret", balancePath = "my-account")
        val model = Model(provider = provider.id, remote = "test", alias = "模型", tools = true, video = false)
        val text = provider.card(listOf(model, model.copy(provider = "another", remote = "other"))).encode()
        for (secret in listOf("test-key-never-share", "private-id", "project-secret", "my-account", "other", model.id))
            assertFalse(secret in text)
        val card = decodeProviderCard(text)
        val created = card.create()
        assertNotEquals(provider.id, created.id)
        assertFalse(created.enabled)
        assertEquals(Protocol.RESPONSES, created.protocol)
        assertEquals("responses", created.chatPath)
        val m = card.models.single().create(created.id)
        assertEquals(created.id, m.provider)
        assertEquals(true, m.tools)
        assertEquals(false, m.video)
        assertEquals("模型", m.alias)
    }

    @Test fun modelTypeAndOutputSurviveSharingAndUseMatchingWireFormat() {
        val p = Provider(name = "sample")
        val model = Model(provider = p.id, remote = "gpt-image-test", kind = ModelKind.CHAT, output = ReplyFormat.JSON)
        assertTrue(model.copy(kind = null).isDrawing())
        assertFalse(model.isDrawing())
        assertThrows(Problem::class.java) { resolve(model.copy(kind = ModelKind.IMAGE), p, false) }
        assertThrows(Problem::class.java) { resolve(model, p, false, drawing = true) }
        val shared = decodeProviderCard(p.card(listOf(model)).encode()).models.single().create(p.id)
        assertEquals(model.kind, shared.kind)
        assertEquals(model.output, shared.output)
        val lines = listOf(Line(USER, "hello"))
        for (protocol in Protocol.entries) {
            val body = ChatBody("test", lines, false, Assistant(maxTokens = 42), p.switchTo(protocol).withTestProject(),
                output = ReplyFormat.JSON) { error("no images") }
            val buffer = okio.Buffer()
            body.writeTo(buffer)
            val raw = buffer.readUtf8()
            assertTrue("JSON" in raw && "42" in raw)
            when (protocol) {
                Protocol.CHAT -> assertTrue("response_format" in raw)
                Protocol.RESPONSES, Protocol.CHATGPT -> assertTrue("\"format\"" in raw && "json_object" in raw)
                Protocol.GEMINI, Protocol.VERTEX -> assertTrue("responseMimeType" in raw && "application/json" in raw)
                Protocol.CLAUDE -> assertFalse("response_format" in raw)
            }
        }
        checkJsonReply("""{"answer":true}""")
        assertThrows(Problem::class.java) { checkJsonReply("not-json") }
        assertThrows(Problem::class.java) { checkJsonReply("[]") }
    }

    @Test fun importRejectsInvalidPathsDuplicateModelsAndUnrelatedQr() {
        val data = deepSeek.card(emptyList())
        for (card in listOf(data.copy(base = "http://example.org"), data.copy(base = "https://u:p@example.org"),
            data.copy(modelsPath = "https://other.example"), data.copy(protocol = Protocol.CHAT, cacheTtl = "5m"),
            data.copy(models = listOf(SharedModel("dup"), SharedModel("dup"))), data.copy(name = "bad\nname"))) {
            assertThrows(Problem::class.java) { card.validate() }
        }
        assertThrows(Problem::class.java) { decodeProviderCard("https://example.org") }
        assertThrows(Problem::class.java) { decodeProviderCard(data.encode().dropLast(1) + ",\"enabled\":true}") }
    }

    @Test fun headersValidateCaseTransportAndControlCharacters() {
        assertEquals("demo", providerHeaders("""{"X-Project":"demo"}""")["X-Project"])
        assertTrue(providerHeaders("").isEmpty())
        for (input in listOf("""{"Host":"proxy"}""", """{"authorization":"Bearer redacted"}""",
            """{"Content-Length":"44"}""", """{"Header":"test\r\nvalue"}""",
            """{"X-Project":"first","x-project":"second"}""", """{"X-Project":2}""", "not json")) {
            assertThrows(Problem::class.java) { providerHeaders(input) }
        }
        val saved = Provider(sealedHeaders = "opaque")
        assertThrows(Problem::class.java) { saved.copy(base = "https://example.org").checkHeadersFor(saved) }
        saved.copy(base = "https://example.org", sealedHeaders = null).checkHeadersFor(saved)
    }

    @Test fun balanceSupportsIndexedNumericFieldsOnly() {
        val data = """{"balance_infos":[{"total_balance":"1.20"},{"total_balance":4}]}"""
        assertEquals("1.20", deepSeek.balanceValue(data))
        val custom = deepSeek.copy(balanceField = "balance_infos.1.total_balance", balanceUnit = "USD")
        assertEquals("4 USD", custom.balanceValue(data))
        assertThrows(Problem::class.java) { custom.balanceValue("{}") }
        assertThrows(Problem::class.java) { custom.copy(balancePath = "https://elsewhere.test").checkBalance() }
        assertThrows(Problem::class.java) { custom.copy(balancePath = "../bad").checkBalance() }
        assertThrows(Problem::class.java) { custom.copy(balanceField = "key").balanceValue("""{"key":"unrelated sensitive data"}""") }
    }
}
