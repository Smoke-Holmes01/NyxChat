package io.nyxchat.android

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol as WireProtocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger

class NetworkTest {
    private fun perform(retry: Boolean, fail: (Int) -> Unit, status: Int = 200, afterHeaders: () -> Unit = {}): Pair<Int, Result<String>> {
        val attempts = AtomicInteger()
        val client = OkHttpClient.Builder().retryOnConnectionFailure(false).addInterceptor { chain ->
            fail(attempts.incrementAndGet())
            Response.Builder().request(chain.request()).protocol(WireProtocol.HTTP_1_1)
                .code(status).message("test").body("{}".toResponseBody()).build()
        }.build()
        val api = OpenAI({ error("photo") }, { Options(retryConnect = retry) }, client)
        val request = Request.Builder().url("https://test.invalid/").build()
        val response = runCatching { runBlocking { api.perform(request) { afterHeaders(); it.string() } } }
        return attempts.get() to response
    }

    @Test fun retryOnceOnlyOnEstablishmentErrors() {
        val recovered = perform(true, { if (it == 1) throw UnknownHostException() })
        assertEquals(2, recovered.first)
        assertEquals("{}", recovered.second.getOrThrow())
        val refused = perform(true, { throw ConnectException() })
        assertEquals(2, refused.first)
        assertTrue(refused.second.exceptionOrNull() is ConnectException)
        for (case in listOf(perform(false, { throw ConnectException() }),
            perform(true, { throw SocketTimeoutException() }), perform(true, { throw IOException("closed") }),
            perform(true, {}, 401), perform(true, {}, 503))) {
            assertEquals(1, case.first)
            assertTrue(case.second.isFailure)
        }
    }

    @Test fun responseProcessingCannotReplayOriginalRequest() {
        // A legacy SSE stream can initiate other calls after its own response has started.
        val consumed = perform(true, {}, afterHeaders = { throw ConnectException("nested connection failed") })
        assertTrue(consumed.second.exceptionOrNull() is ConnectException)
        assertEquals(1, consumed.first)
    }

    @Test fun requestAlreadySentCannotReplayOnLateConnectionFailure() {
        val count = AtomicInteger()
        val local = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        local.createContext("/") { exchange ->
            count.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        local.start()
        try {
            val client = OkHttpClient.Builder().retryOnConnectionFailure(false).addNetworkInterceptor { chain ->
                chain.proceed(chain.request()).close()
                throw ConnectException("error after sending")
            }.build()
            val api = OpenAI({ error("photo") }, { Options(retryConnect = true) }, client)
            val query = Request.Builder().url("http://127.0.0.1:${local.address.port}/").build()
            assertThrows(ConnectException::class.java) { runBlocking { api.perform(query) { it.string() } } }
            assertEquals(1, count.get())
        } finally { local.stop(0) }
    }

    @Test fun malformedProxyOrAgentRejectedBeforeConnecting() {
        val valid = Options(proxyType = "SOCKS5", proxyHost = "127.0.0.1", proxyPort = 1080)
        valid.checkNetwork()
        for (item in listOf(valid.copy(proxyType = "HTTPS"), valid.copy(proxyPort = 65536),
            valid.copy(proxyHost = "user:pass@proxy"), valid.copy(proxyHost = "https://proxy"),
            valid.copy(userAgent = "test\r\nOther: x"), valid.copy(userAgent = "x".repeat(257)))) {
            assertThrows(Problem::class.java) { item.checkNetwork() }
        }
    }
}
