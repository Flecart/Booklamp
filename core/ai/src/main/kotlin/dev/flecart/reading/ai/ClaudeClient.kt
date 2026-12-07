package dev.flecart.reading.ai

import dev.flecart.reading.model.AiConfig
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.ProbeResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * CONTRACT (frozen): Anthropic Messages API client for an AxonHub proxy.
 * POST {baseUrl}/v1/messages, headers: x-api-key, anthropic-version: 2023-06-01, content-type: application/json.
 * Body: {model, max_tokens, system, messages:[{role, content}]}. Returns concatenated text blocks.
 * Errors -> Result.failure(AiException) with a human-readable message (network error vs HTTP status).
 * Must run on Dispatchers.IO internally (callers may be on Main).
 *
 * Streaming (additive): pass [complete]'s `onText` to request `"stream": true`. It is called on a
 * background thread with the full text received so far, after each text delta; the returned
 * Result is the same final text (or the same errors) as without streaming.
 */
class ClaudeClient(
    private val config: AiConfig,
    private val http: OkHttpClient = OkHttpClient(),
    /** Seconds the reachability check may take (a phone on mobile data may need several for TLS alone). */
    private val probeTimeoutS: Long = PROBE_TIMEOUT_S,
) {
    suspend fun complete(
        system: String,
        messages: List<ChatMessage>,
        maxTokens: Int = config.maxTokens,
        onText: ((String) -> Unit)? = null,
    ): Result<String> =
        withContext(Dispatchers.IO) {
            val request = try {
                buildRequest(system, messages, maxTokens, stream = onText != null)
            } catch (e: IllegalArgumentException) {
                return@withContext Result.failure(AiException("Invalid base URL or API key: ${e.message}", cause = e))
            }
            val (code, body) = try {
                http.newCall(request).await(onText?.let { SseText(it) })
            } catch (e: AiException) {
                return@withContext Result.failure(e)
            } catch (e: IOException) {
                return@withContext Result.failure(
                    AiException("Network error: ${e.message ?: e.javaClass.simpleName} (is the VPN on?)", cause = e),
                )
            }
            if (code !in 200..299) return@withContext Result.failure(httpError(code, body))
            if (onText != null) return@withContext Result.success(body)
            try {
                val parsed = JSON.decodeFromString(MessagesResponse.serializer(), body)
                Result.success(parsed.content.filter { it.type == "text" }.joinToString("") { it.text.orEmpty() })
            } catch (e: Exception) {
                Result.failure(AiException("Unexpected response from server: ${excerpt(body)}", code, e))
            }
        }

    /**
     * Reachability/auth check. First `GET {baseUrl}/v1/models?limit=1`: no generation, so it answers as fast
     * as the network allows and costs no tokens. A proxy without that endpoint (any status but 2xx/401/403)
     * gets the old check, a max_tokens=1 message. [ProbeResult.Unreachable.reason] says what failed, after
     * how long and for which URL, so a "not reachable" can be told apart (DNS, timeout, refused…).
     */
    suspend fun probe(): ProbeResult = withContext(Dispatchers.IO) {
        val probeHttp = http.newBuilder()
            .connectTimeout(probeTimeoutS, TimeUnit.SECONDS)
            .readTimeout(probeTimeoutS, TimeUnit.SECONDS)
            .writeTimeout(probeTimeoutS, TimeUnit.SECONDS)
            .callTimeout(probeTimeoutS + 2, TimeUnit.SECONDS)
            .build()
        val models = try {
            Request.Builder()
                .url(config.baseUrl.trimEnd('/') + "/v1/models?limit=1")
                .header("x-api-key", config.apiKey)
                .header("anthropic-version", ANTHROPIC_VERSION)
                .get()
                .build()
        } catch (e: IllegalArgumentException) {
            return@withContext ProbeResult.Unreachable("Invalid base URL or API key: ${e.message}")
        }
        probeHttp.check(models)?.let { return@withContext it }
        probeHttp.check(buildRequest("", listOf(ChatMessage(ChatRole.USER, "ping")), 1), fallback = true)!!
    }

    /** One probe request: its result, or null when [fallback] is false and the status leaves it open. */
    private suspend fun OkHttpClient.check(request: Request, fallback: Boolean = false): ProbeResult? {
        val started = System.nanoTime()
        val (code, body) = try {
            newCall(request).await()
        } catch (e: IOException) {
            val s = (System.nanoTime() - started) / 1e9
            val what = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            return ProbeResult.Unreachable("$what (${e.javaClass.simpleName}, after ${"%.1f".format(s)} s, ${request.url.withoutQuery()})")
        }
        return when (code) {
            in 200..299 -> ProbeResult.Ok
            401, 403 -> ProbeResult.AuthFailed(code)
            else -> if (fallback) ProbeResult.BadResponse(code, excerpt(body)) else null
        }
    }

    private fun okhttp3.HttpUrl.withoutQuery() = "$scheme://$host${if (port != okhttp3.HttpUrl.defaultPort(scheme)) ":$port" else ""}$encodedPath"

    private fun buildRequest(system: String, messages: List<ChatMessage>, maxTokens: Int, stream: Boolean = false): Request {
        val payload = MessagesRequest(
            model = config.model,
            maxTokens = maxTokens,
            system = system.ifEmpty { null },
            stream = stream.takeIf { it },
            messages = messages.map {
                WireMessage(role = if (it.role == ChatRole.USER) "user" else "assistant", content = it.text)
            },
        )
        return Request.Builder()
            .url(config.baseUrl.trimEnd('/') + "/v1/messages")
            .header("x-api-key", config.apiKey)
            .header("anthropic-version", ANTHROPIC_VERSION)
            .header("content-type", "application/json")
            .post(JSON.encodeToString(MessagesRequest.serializer(), payload).toRequestBody(JSON_MEDIA))
            .build()
    }

    private fun httpError(code: Int, body: String): AiException {
        val apiMessage = runCatching { JSON.decodeFromString(ErrorResponse.serializer(), body).error?.message }.getOrNull()
        val detail = apiMessage ?: excerpt(body)
        val msg = when (code) {
            401, 403 -> "Authentication failed (HTTP $code): check the API key"
            429 -> "Rate limited, try again shortly (HTTP 429): $detail"
            529 -> "Claude is overloaded, try again shortly (HTTP 529): $detail"
            else -> "HTTP $code: $detail"
        }
        return AiException(msg, code)
    }

    private companion object {
        const val ANTHROPIC_VERSION = "2023-06-01"
        const val PROBE_TIMEOUT_S = 10L
        val JSON_MEDIA = "application/json".toMediaType()
        val JSON = Json { ignoreUnknownKeys = true; explicitNulls = false }

        fun excerpt(body: String): String = body.trim().let { if (it.length > 300) it.take(300) + "…" else it }
    }
}

/**
 * Accumulates the text of an Anthropic SSE stream (`event:`/`data:` lines, with or without a space
 * after the colon). Reports the text so far to [onText] after every text delta; a mid-stream
 * `error` event becomes an [AiException].
 */
internal class SseText(private val onText: (String) -> Unit) {
    private val text = StringBuilder()

    fun line(line: String) {
        if (!line.startsWith("data:")) return
        val event = runCatching { SSE_JSON.parseToJsonElement(line.substring(5).trim()).jsonObject }.getOrNull() ?: return
        when (event["type"]?.jsonPrimitive?.content) {
            "content_block_delta" -> {
                val delta = event["delta"]?.jsonObject ?: return
                if (delta["type"]?.jsonPrimitive?.content != "text_delta") return
                text.append(delta["text"]?.jsonPrimitive?.content.orEmpty())
                onText(text.toString())
            }
            "error" -> throw AiException(
                "Stream error: " + (event["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content ?: "unknown"),
            )
        }
    }

    fun result(): String = text.toString()

    private companion object { val SSE_JSON = Json { ignoreUnknownKeys = true } }
}

/**
 * Executes the call asynchronously; cancelling the coroutine cancels the OkHttp call.
 * With [sse], a 2xx body is read line by line as it arrives and the accumulated text is returned.
 */
private suspend fun Call.await(sse: SseText? = null): Pair<Int, String> = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            val result = try {
                response.use {
                    val source = it.body?.source()
                    if (sse == null || !it.isSuccessful || source == null) return@use it.code to (it.body?.string() ?: "")
                    while (cont.isActive) sse.line(source.readUtf8Line() ?: break)
                    it.code to sse.result()
                }
            } catch (e: AiException) {
                if (cont.isActive) cont.resumeWithException(e)
                return
            } catch (e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
                return
            }
            if (cont.isActive) cont.resume(result)
        }
    })
}

@Serializable
private data class MessagesRequest(
    val model: String,
    @SerialName("max_tokens") val maxTokens: Int,
    val system: String? = null,
    val messages: List<WireMessage>,
    val stream: Boolean? = null,
)

@Serializable
private data class WireMessage(val role: String, val content: String)

@Serializable
private data class MessagesResponse(val content: List<ContentBlock> = emptyList())

@Serializable
private data class ContentBlock(val type: String, val text: String? = null)

@Serializable
private data class ErrorResponse(val error: ErrorBody? = null)

@Serializable
private data class ErrorBody(val type: String? = null, val message: String? = null)

class AiException(message: String, val httpCode: Int? = null, cause: Throwable? = null) : Exception(message, cause)

/** Loads prompt templates from resources/prompts/<name>.md and fills {{placeholders}}. Unknown placeholder -> error. */
object Prompts {
    private val PLACEHOLDER = Regex("""\{\{\s*([A-Za-z0-9_]+)\s*\}\}""")
    private val ANY_PLACEHOLDER = Regex("""\{\{.*?\}\}""")
    private val HTML_COMMENT = Regex("""<!--.*?-->[ \t]*\r?\n?""", RegexOption.DOT_MATCHES_ALL)

    fun load(name: String): String {
        val path = "prompts/$name.md"
        val stream = Prompts::class.java.classLoader?.getResourceAsStream(path)
            ?: throw IllegalArgumentException("Prompt template not found: $path")
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /**
     * Replaces every `{{name}}` with `vars[name]` in a single pass (values are not re-expanded).
     * HTML comments (used to document placeholders at the top of each template) are stripped first,
     * together with the line break that follows them; no other whitespace is changed.
     * Throws [IllegalArgumentException] if any `{{...}}` in the template is left unreplaced.
     */
    fun render(template: String, vars: Map<String, String>): String {
        val body = HTML_COMMENT.replace(template, "")
        val unresolved = ANY_PLACEHOLDER.findAll(body)
            .filter { m -> PLACEHOLDER.matchEntire(m.value)?.groupValues?.get(1)?.let { it in vars } != true }
            .map { it.value }
            .toSet()
        require(unresolved.isEmpty()) { "Unreplaced placeholders in prompt: ${unresolved.joinToString()}" }
        return PLACEHOLDER.replace(body) { m -> vars.getValue(m.groupValues[1]) }
    }
}
