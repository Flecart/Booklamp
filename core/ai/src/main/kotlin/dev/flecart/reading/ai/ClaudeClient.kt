package dev.flecart.reading.ai

import dev.flecart.reading.model.AiConfig
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ProbeResult
import okhttp3.OkHttpClient

/**
 * CONTRACT (frozen): Anthropic Messages API client for an AxonHub proxy.
 * POST {baseUrl}/v1/messages, headers: x-api-key, anthropic-version: 2023-06-01, content-type: application/json.
 * Body: {model, max_tokens, system, messages:[{role, content}]}. Returns concatenated text blocks.
 * Errors -> Result.failure(AiException) with a human-readable message (network error vs HTTP status).
 * Must run on Dispatchers.IO internally (callers may be on Main).
 */
class ClaudeClient(
    private val config: AiConfig,
    private val http: OkHttpClient = OkHttpClient(),
) {
    suspend fun complete(system: String, messages: List<ChatMessage>, maxTokens: Int = config.maxTokens): Result<String> =
        TODO("Wave 1: :core:ai agent")

    /** Cheap reachability/auth check with a ~3 s timeout (tiny max_tokens=1 request). */
    suspend fun probe(): ProbeResult = TODO("Wave 1: :core:ai agent")
}

class AiException(message: String, val httpCode: Int? = null, cause: Throwable? = null) : Exception(message, cause)

/** Loads prompt templates from resources/prompts/<name>.md and fills {{placeholders}}. Unknown placeholder -> error. */
object Prompts {
    fun load(name: String): String = TODO("Wave 1: :core:ai agent")
    fun render(template: String, vars: Map<String, String>): String = TODO("Wave 1: :core:ai agent")
}
