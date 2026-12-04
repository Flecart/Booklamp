package dev.flecart.reading.model

/** AxonHub / Anthropic Messages API configuration (entered in Settings). */
data class AiConfig(
    val baseUrl: String,          // e.g. "http://10.0.0.5:8090/anthropic" ; client appends "/v1/messages"
    val apiKey: String,
    val model: String = "claude-sonnet-5-5",
    val maxTokens: Int = 1024,
)

enum class ChatRole { USER, ASSISTANT }
data class ChatMessage(val role: ChatRole, val text: String)

sealed interface ProbeResult {
    data object Ok : ProbeResult
    data class Unreachable(val reason: String) : ProbeResult      // network error / timeout -> likely VPN off
    data class AuthFailed(val httpCode: Int) : ProbeResult         // 401/403 -> bad key
    data class BadResponse(val httpCode: Int, val body: String) : ProbeResult
}

/** Tutor skill map, persisted as JSON. Levels 0..5 like the socratic-tutor skill. */
data class SkillMap(val skills: List<Skill>) {
    data class Skill(val id: String, val label: String, val level: Int, val evidence: Int = 0)
}
