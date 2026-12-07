package dev.flecart.reading.ai

import dev.flecart.reading.model.AiConfig
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.ProbeResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ClaudeClientTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer().apply { start() } }
    @After fun tearDown() { server.shutdown() }

    private fun client(baseSuffix: String = "/anthropic/") = ClaudeClient(
        AiConfig(baseUrl = server.url(baseSuffix).toString(), apiKey = "sk-test", model = "claude-test", maxTokens = 77),
    )

    private fun ok(body: String) = MockResponse().setResponseCode(200).setHeader("content-type", "application/json").setBody(body)

    @Test fun requestShapeAndTextConcatenation() = runBlocking {
        server.enqueue(ok("""{"id":"m1","type":"message","role":"assistant","model":"x","stop_reason":"end_turn",
            "content":[{"type":"text","text":"你好"},{"type":"thinking","thinking":"hmm"},{"type":"text","text":"，世界"}],
            "usage":{"input_tokens":1,"output_tokens":2}}"""))
        val result = client().complete(
            "SYS",
            listOf(ChatMessage(ChatRole.USER, "问"), ChatMessage(ChatRole.ASSISTANT, "答"), ChatMessage(ChatRole.USER, "再问")),
        )
        assertEquals("你好，世界", result.getOrThrow())

        val req = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", req.method)
        assertEquals("/anthropic/v1/messages", req.path)
        assertEquals("sk-test", req.getHeader("x-api-key"))
        assertEquals("2023-06-01", req.getHeader("anthropic-version"))
        assertTrue(req.getHeader("content-type")!!.startsWith("application/json"))
        val json = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals("claude-test", json["model"]!!.jsonPrimitive.content)
        assertEquals(77, json["max_tokens"]!!.jsonPrimitive.int)
        assertEquals("SYS", json["system"]!!.jsonPrimitive.content)
        val msgs = json["messages"]!!.jsonArray
        assertEquals(listOf("user", "assistant", "user"), msgs.map { it.jsonObject["role"]!!.jsonPrimitive.content })
        assertEquals("再问", msgs[2].jsonObject["content"]!!.jsonPrimitive.content)
    }

    private fun sse(vararg events: String) = MockResponse().setResponseCode(200)
        .setHeader("content-type", "text/event-stream")
        .setBody(events.joinToString("") { "event:x\ndata:$it\n\n" })

    private fun delta(text: String) = """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"$text"}}"""

    @Test fun streamingReportsTextSoFarAndReturnsFullText() = runBlocking {
        server.enqueue(sse(
            """{"type":"message_start","message":{"id":"m","content":[]}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
            delta("你好"),
            """{"type":"ping"}""",
            delta("，世界"),
            """{"type":"message_stop"}""",
        ))
        val seen = mutableListOf<String>()
        val result = client().complete("SYS", listOf(ChatMessage(ChatRole.USER, "问")), onText = { seen += it })
        assertEquals("你好，世界", result.getOrThrow())
        assertEquals(listOf("你好", "你好，世界"), seen)
        val json = Json.parseToJsonElement(server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
        assertEquals("true", json["stream"]!!.jsonPrimitive.content)
    }

    @Test fun nonStreamingRequestHasNoStreamField() = runBlocking {
        server.enqueue(ok("""{"content":[{"type":"text","text":"ok"}]}"""))
        client().complete("SYS", listOf(ChatMessage(ChatRole.USER, "问")))
        val json = Json.parseToJsonElement(server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
        assertTrue("stream" !in json)
    }

    @Test fun streamingErrorEventFails() = runBlocking {
        server.enqueue(sse(delta("半"), """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}"""))
        val e = client().complete("S", listOf(ChatMessage(ChatRole.USER, "q")), onText = {}).exceptionOrNull()
        assertTrue(e is AiException && e.message!!.contains("Overloaded"))
    }

    @Test fun streamingHttpErrorUsesNormalErrorPath() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"bad key"}}"""))
        var called = false
        val e = client().complete("S", listOf(ChatMessage(ChatRole.USER, "q")), onText = { called = true }).exceptionOrNull()
        assertTrue(e is AiException && (e as AiException).httpCode == 401)
        assertTrue(!called)
    }

    @Test fun baseUrlWithoutTrailingSlashAndMaxTokensOverride() = runBlocking {
        server.enqueue(ok("""{"content":[]}"""))
        val c = ClaudeClient(AiConfig(baseUrl = server.url("/anthropic").toString(), apiKey = "k"))
        assertEquals("", c.complete("", listOf(ChatMessage(ChatRole.USER, "hi")), maxTokens = 5).getOrThrow())
        val req = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/anthropic/v1/messages", req.path)
        val json = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals(5, json["max_tokens"]!!.jsonPrimitive.int)
        assertFalse("empty system omitted", json.containsKey("system"))
    }

    private fun failure(code: Int, body: String): AiException = runBlocking {
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))
        val r = client().complete("s", listOf(ChatMessage(ChatRole.USER, "x")))
        assertTrue(r.isFailure)
        r.exceptionOrNull() as AiException
    }

    @Test fun authErrors() {
        for (code in listOf(401, 403)) {
            val e = failure(code, """{"type":"error","error":{"type":"authentication_error","message":"bad key"}}""")
            assertEquals(code, e.httpCode)
            assertTrue(e.message!!, e.message!!.contains("Authentication failed"))
        }
    }

    @Test fun overloadedErrorsCarryApiMessage() {
        val e429 = failure(429, """{"type":"error","error":{"type":"rate_limit_error","message":"slow down"}}""")
        assertEquals(429, e429.httpCode)
        assertTrue(e429.message!!, e429.message!!.contains("slow down"))
        val e529 = failure(529, """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""")
        assertEquals(529, e529.httpCode)
        assertTrue(e529.message!!, e529.message!!.contains("overloaded") && e529.message!!.contains("Overloaded"))
    }

    @Test fun otherErrorsIncludeBodyExcerpt() {
        val e = failure(502, "<html>Bad gateway from proxy</html>" + "x".repeat(1000))
        assertEquals(502, e.httpCode)
        assertTrue(e.message!!.contains("HTTP 502"))
        assertTrue(e.message!!.contains("Bad gateway from proxy"))
        assertTrue("excerpt is truncated", e.message!!.length < 400)
    }

    @Test fun malformedSuccessBodyIsFailure() {
        server.enqueue(ok("not json"))
        val r = runBlocking { client().complete("s", listOf(ChatMessage(ChatRole.USER, "x"))) }
        assertTrue(r.exceptionOrNull() is AiException)
    }

    @Test fun networkErrorIsFailureWithoutHttpCode() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        val r = client().complete("s", listOf(ChatMessage(ChatRole.USER, "x")))
        val e = r.exceptionOrNull() as AiException
        assertEquals(null, e.httpCode)
        assertTrue(e.message!!, e.message!!.startsWith("Network error"))
    }

    @Test fun cancellationCancelsCall() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val canceled = CountDownLatch(1)
        val http = OkHttpClient.Builder()
            .eventListener(object : EventListener() {
                override fun canceled(call: Call) = canceled.countDown()
            })
            .build()
        val c = ClaudeClient(AiConfig(baseUrl = server.url("/").toString(), apiKey = "k"), http)
        val job = async(Dispatchers.Default) { c.complete("s", listOf(ChatMessage(ChatRole.USER, "x"))) }
        server.takeRequest(2, TimeUnit.SECONDS)!!
        job.cancel()
        runCatching { job.await() }
        assertTrue(job.isCancelled)
        assertTrue("OkHttp call was cancelled", canceled.await(2, TimeUnit.SECONDS))
        assertEquals(0, http.dispatcher.runningCallsCount())
    }

    @Test fun probeOkFromModelsListWithoutGenerating() = runBlocking {
        server.enqueue(ok("""{"data":[]}"""))
        assertEquals(ProbeResult.Ok, client().probe())
        val r = server.takeRequest()
        assertEquals("GET", r.method)
        assertEquals("/anthropic/v1/models?limit=1", r.path)
        assertEquals(1, server.requestCount)
    }

    @Test fun probeFallsBackToATinyMessageWithoutModelsEndpoint() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(ok("""{"content":[{"type":"text","text":"p"}]}"""))
        assertEquals(ProbeResult.Ok, client().probe())
        server.takeRequest()
        val json = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(1, json["max_tokens"]!!.jsonPrimitive.int)
    }

    @Test fun probeAuthFailed() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(ProbeResult.AuthFailed(401), client().probe())
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(403))
        assertEquals(ProbeResult.AuthFailed(403), client().probe())
    }

    @Test fun probeBadResponse() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(404).setBody("no route"))
        assertEquals(ProbeResult.BadResponse(404, "no route"), client().probe())
    }

    @Test fun probeTimeoutIsUnreachableWithItsReason() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val started = System.nanoTime()
        val r = ClaudeClient(AiConfig(baseUrl = server.url("/anthropic").toString(), apiKey = "secret-key"), probeTimeoutS = 1).probe()
        val elapsedS = (System.nanoTime() - started) / 1e9
        assertTrue(r.toString(), r is ProbeResult.Unreachable)
        assertTrue("took $elapsedS s", elapsedS < 4)
        val reason = (r as ProbeResult.Unreachable).reason
        assertTrue(reason, "timeout" in reason && "/anthropic/v1/models" in reason && "after" in reason)
        assertFalse(reason, "secret-key" in reason || "limit=1" in reason)
    }

    @Test fun probeConnectionRefusedIsUnreachable() = runBlocking {
        val url = server.url("/anthropic").toString()
        server.shutdown()
        val r = ClaudeClient(AiConfig(baseUrl = url, apiKey = "k")).probe()
        assertTrue(r.toString(), r is ProbeResult.Unreachable)
    }
}
