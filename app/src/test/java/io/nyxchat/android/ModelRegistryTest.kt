package io.nyxchat.android

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol as HttpProtocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class ModelRegistryTest {
    @get:Rule val temp = TemporaryFolder()

    private val fixture = """
        {
          "anthropic": {
            "models": {
              "claude-sonnet-4-5": {
                "reasoning": true,
                "tool_call": true,
                "modalities": { "input": ["text", "image", "pdf"], "output": ["text"] },
                "limit": { "context": 200000, "output": 64000 },
                "cost": { "input": 3, "output": 15 }
              }
            }
          },
          "openrouter": {
            "models": {
              "anthropic/claude-sonnet-4.5": {
                "reasoning": true,
                "tool_call": true,
                "modalities": { "input": ["text", "image"], "output": ["text"] },
                "limit": { "context": 1000000 },
                "canonical_model_id": "anthropic/claude-sonnet-4-5"
              },
              "openai/gpt-oss-120b": {
                "reasoning": true,
                "tool_call": true,
                "modalities": { "input": ["text"], "output": ["text"] },
                "limit": { "context": 131072 }
              },
              "moonshotai/kimi-k3": {
                "reasoning": true,
                "tool_call": true,
                "modalities": { "input": ["text", "image"], "output": ["text"] }
              }
            }
          },
          "siliconflow": {
            "models": {
              "Pro/deepseek-ai/DeepSeek-V3": {
                "reasoning": false,
                "tool_call": true,
                "modalities": { "input": ["text"], "output": ["text"] },
                "limit": { "context": 164000 }
              },
              "kimi-k3": {
                "reasoning": true,
                "tool_call": null,
                "modalities": { "input": ["text"], "output": ["text"] }
              }
            }
          },
          "alibaba": {
            "models": {
              "kimi-k3": {
                "reasoning": true,
                "tool_call": true,
                "modalities": { "input": ["text", "image"], "output": ["text"] }
              },
              "qwen-image-only": {
                "modalities": { "input": ["text"], "output": ["image"] }
              }
            }
          }
        }
    """.trimIndent()

    private fun generateCatalogJson(count: Int, marker: String = "gen-model"): String {
        val entries = (1..count).joinToString(",") { i ->
            """"$marker-$i":{"modalities":{"input":["text","image"],"output":["text"]},"tool_call":true,"reasoning":true,"limit":{"context":128000}}"""
        }
        return """{"synthetic":{"models":{$entries}}}"""
    }

    @Test fun bundledModelsDevCatalogLoadsAndRecognizesMajorModels() {
        val file = listOf(
            File("src/main/assets/models_dev.json"),
            File("app/src/main/assets/models_dev.json"),
        ).first { it.isFile }
        val catalog = file.inputStream().use { ModelsDevCatalog.decode(it) }
        assertTrue("Expected >1000 catalog entries, got ${catalog.size}", catalog.size > 1000)

        try {
            ModelRegistry.setCatalogForTest(catalog, disableDiskFallback = true)

            val gpt4o = ModelRegistry.inspect("gpt-4o")!!
            assertTrue(gpt4o.vision)
            assertTrue(gpt4o.tools)
            assertFalse(gpt4o.reasoning)
            assertEquals(128000, gpt4o.contextLength)

            val claude = ModelRegistry.inspect("anthropic/claude-sonnet-4.5")!!
            assertTrue(claude.vision)
            assertTrue(claude.tools)
            assertTrue(claude.reasoning)
            assertEquals(200000, claude.contextLength)

            val gemini = ModelRegistry.inspect("google/gemini-2.5-pro")!!
            assertTrue(gemini.vision)
            assertTrue(gemini.tools)
            assertTrue(gemini.reasoning)
            assertTrue(gemini.audio)
            assertTrue(gemini.video)
            assertEquals(1048576, gemini.contextLength)

            val gemini31 = ModelRegistry.inspect("gemini-3.1-pro-preview")!!
            assertTrue(gemini31.vision && gemini31.tools && gemini31.reasoning)

            val kimi = ModelRegistry.inspect("kimi-k2.5")!!
            assertTrue(kimi.vision && kimi.tools && kimi.reasoning)
            assertEquals(262144, kimi.contextLength)

            val qwen = ModelRegistry.inspect("qwen3.5-9b")!!
            assertTrue(qwen.vision && qwen.tools && qwen.reasoning)

            val deepseekChat = ModelRegistry.inspect("deepseek-chat")!!
            assertFalse(deepseekChat.vision)
            assertTrue(deepseekChat.tools)

            val deepseekV3 = ModelRegistry.inspect("Pro/deepseek-ai/DeepSeek-V3:free")!!
            assertFalse(deepseekV3.vision)
            assertTrue(deepseekV3.tools)
            assertEquals(164000, deepseekV3.contextLength)

            val imageModel = Model(provider = "custom", remote = "gemini-2.5-flash-image")
            assertEquals(ModelKind.IMAGE, imageModel.inferredKind())
        } finally {
            ModelRegistry.setCatalogForTest(null, disableDiskFallback = false)
        }
    }

    @Test fun catalogMajorityVotingAndSlimRoundTrip() {
        val catalog = ModelsDevCatalog.decode(fixture.byteInputStream())
        val kimi = catalog.find("kimi-k3")!!
        assertTrue(kimi.vision)
        assertTrue(kimi.tools)
        assertTrue(kimi.reasoning)
        assertNull(kimi.contextLength)

        val claude = catalog.find("claude-sonnet-4-5")!!
        assertEquals(1_000_000, claude.contextLength)

        assertEquals(131072, catalog.find("openai/gpt-oss-120b:free")!!.contextLength)

        val imageOnly = catalog.find("qwen-image-only")!!
        assertTrue(imageOnly.imageOutput)
        assertTrue(imageOnly.imageOnlyOutput)

        val out = ByteArrayOutputStream()
        catalog.encodeTo(out)
        val encoded = out.toString(Charsets.UTF_8)
        assertFalse("cost" in encoded)
        assertFalse("pdf" in encoded)

        val roundTripped = ModelsDevCatalog.decode(encoded.byteInputStream())
        assertEquals(catalog.size, roundTripped.size)
        assertTrue(roundTripped.find("kimi-k3")!!.vision)
        assertTrue(roundTripped.find("qwen-image-only")!!.imageOnlyOutput)
    }

    @Test fun tokenDslFallbackAndSyntheticUnknownModels() {
        try {
            ModelRegistry.setCatalogForTest(null, disableDiskFallback = true)

            val gpt5 = ModelRegistry.inspect("gpt-5")!!
            assertTrue(gpt5.vision && gpt5.tools && gpt5.reasoning)

            val gpt51 = ModelRegistry.inspect("gpt-5.1")!!
            assertTrue(gpt51.vision && gpt51.tools && gpt51.reasoning)

            assertNull(ModelRegistry.inspect("gpt-5-chat"))

            val muse = ModelRegistry.inspect("muse-spark")!!
            assertTrue(muse.vision && muse.tools && muse.reasoning)

            val gemini = ModelRegistry.inspect("gemini-2.5-pro")!!
            assertTrue(gemini.vision && gemini.audio && gemini.video && gemini.tools && gemini.reasoning)

            // Ensure 8b / 32k magnitude suffixes are not treated as version tokens.
            val qwen3 = ModelRegistry.inspect("qwen3-8b")!!
            assertTrue(qwen3.tools && qwen3.reasoning)
            assertFalse(qwen3.vision)

            val qwenVl = ModelRegistry.inspect("qwen2.5-vl-7b-instruct")!!
            assertTrue(qwenVl.vision && qwenVl.tools)

            val gpt35 = ModelRegistry.inspect("gpt-3.5-turbo")!!
            assertFalse(gpt35.vision)
            assertTrue(gpt35.tools)

            // Synthetic fixture IDs must stay unknown (null).
            for (synthetic in listOf("m", "example", "pick-two", "local-manual", "test-vision")) {
                assertNull("Expected null profile for $synthetic", ModelRegistry.inspect(synthetic))
                assertNull("Expected null canSee for $synthetic", Model(provider = "custom", remote = synthetic).canSee())
            }
        } finally {
            ModelRegistry.setCatalogForTest(null, disableDiskFallback = false)
        }
    }

    @Test fun nyxCapabilitiesAndManualOverridesSurviveSync() {
        val base = Model(provider = "nyxai-1-1", remote = "opaque-slot", alias = "Gemini 2.5 Pro")
        val enriched = base.withNyxCapabilities("gemini-2.5-pro")
        assertEquals(ModelKind.CHAT, enriched.kind)
        assertEquals(true, enriched.canSee())
        assertEquals(true, enriched.canReason())
        assertEquals(true, enriched.canTools())
        assertTrue(enriched.canHear())
        assertTrue(enriched.canWatch())
        assertTrue(enriched.effectiveWindow() > 0)

        val overridden = enriched.copy(vision = false, window = 64000)
        assertEquals(false, overridden.canSee())
        assertEquals(64000, overridden.effectiveWindow())
    }

    @Test fun updaterHandlesLocalCacheEtagNotModifiedAndRefresh() {
        runBlocking {
            val cacheDir = temp.newFolder("models_dev")
            var capturedIfNoneMatch: String? = null
            var mode = "valid"
            val updatedJson = generateCatalogJson(105, "fresh-model")
            val tinyJson = generateCatalogJson(10, "tiny-model")

            val client = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    capturedIfNoneMatch = req.header("If-None-Match")
                    when (mode) {
                        "304" -> Response.Builder()
                            .request(req)
                            .protocol(HttpProtocol.HTTP_1_1)
                            .code(304)
                            .message("Not Modified")
                            .body("".toResponseBody(null))
                            .build()
                        "tiny" -> Response.Builder()
                            .request(req)
                            .protocol(HttpProtocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("ETag", "\"v-tiny\"")
                            .body(tinyJson.toResponseBody("application/json".toMediaType()))
                            .build()
                        else -> Response.Builder()
                            .request(req)
                            .protocol(HttpProtocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("ETag", "\"v2\"")
                            .body(updatedJson.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                }
                .build()
            val api = OpenAI({ File(temp.root, it) }, { Options() }, client)
            val updater = ModelsDevUpdater(
                api = api,
                dir = cacheDir,
                openBundledAsset = { fixture.byteInputStream() },
                catalogUrl = "https://models.dev/api.json",
                isInstrumentationTest = { false },
            )

            try {
                updater.awaitLocalLoaded()
                assertTrue(ModelRegistry.inspect("kimi-k3")!!.vision)

                mode = "tiny"
                assertFalse(updater.refresh(useEtag = false))
                assertFalse(File(cacheDir, "api.json").exists())

                mode = "valid"
                assertTrue(updater.refresh(useEtag = false))
                assertTrue(File(cacheDir, "api.json").isFile)
                assertEquals("\"v2\"", File(cacheDir, "etag").readText().trim())
                assertTrue(ModelRegistry.inspect("fresh-model-42")!!.vision)

                mode = "304"
                assertFalse(updater.refresh(useEtag = true))
                assertEquals("\"v2\"", capturedIfNoneMatch)
                assertTrue(ModelRegistry.inspect("fresh-model-42")!!.vision)
            } finally {
                ModelRegistry.setCatalogForTest(null, disableDiskFallback = false)
            }
        }
    }
}
