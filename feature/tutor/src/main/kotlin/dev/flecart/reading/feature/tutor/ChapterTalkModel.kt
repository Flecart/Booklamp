package dev.flecart.reading.feature.tutor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.flecart.reading.ai.TutorProtocol
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.SkillMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class Bubble(val role: ChatRole, val text: String)

internal data class ChapterTalkUi(
    val loading: Boolean = true,
    val loadError: String? = null,
    val chapterTitle: String = "",
    /** null while checking. */
    val status: AiStatus? = null,
    val bubbles: List<Bubble> = emptyList(),
    val typing: Boolean = false,
    /** The tutor's reply so far while [typing] (streamed), protocol blocks hidden. */
    val streamed: String = "",
    val error: String? = null,
    val skills: SkillMap = SkillMap(emptyList()),
    /** e.g. "Skill up: 把 / 被 → 2"; cleared when the learner sends the next message. */
    val skillChange: String? = null,
) {
    val aiReady get() = status?.hint == NetworkHint.OK
    val canSend get() = aiReady && !loading && !typing && error == null && bubbles.isNotEmpty()
}

/**
 * Chapter talk conversation. The transcript lives here so it survives rotation. The first user turn
 * ([ChapterTalkLogic.START]) is sent automatically and never shown.
 */
internal class ChapterTalkViewModel(
    private val graph: AppGraph,
    private val bookId: Long,
    private val chapterIndex: Int,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val _ui = MutableStateFlow(ChapterTalkUi())
    val ui: StateFlow<ChapterTalkUi> = _ui.asStateFlow()

    private val transcript = mutableListOf<ChatMessage>()
    private var system: String? = null
    private var modelCalled = false
    private var saved = false

    init {
        load()
    }

    private fun load() {
        viewModelScope.launch {
            try {
                val chapter = graph.library.chapter(bookId, chapterIndex)
                val due = graph.cards.dueCards(nowMillis(), 50).map { it.word }.distinct().take(8)
                var skills = graph.tutor.skillMap()
                if (skills.skills.isEmpty()) {
                    skills = TutorProtocol.DEFAULT_SKILL_MAP
                    graph.tutor.saveSkillMap(skills)
                }
                system = TutorProtocol.chapterTalkSystem(
                    level = "4",
                    chapterTitle = chapter.title,
                    chapterExcerpt = ChapterTalkLogic.excerpt(chapter),
                    dueWords = due.joinToString("、").ifEmpty { "(none)" },
                    skillMapJson = ChapterTalkLogic.skillMapJson(skills),
                )
                _ui.update { it.copy(loading = false, chapterTitle = chapter.title, skills = skills) }
                checkStatus()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(loading = false, loadError = e.message ?: "Couldn't open this chapter") }
            }
        }
    }

    /** Re-probes AxonHub; once reachable, requests the tutor's first message (only once). */
    fun checkStatus() {
        if (system == null) return
        _ui.update { it.copy(status = null) }
        viewModelScope.launch {
            val status = try {
                graph.ai.status()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AiStatus(NetworkHint.OTHER_ERROR, vpnActive = false, probe = null)
            }
            _ui.update { it.copy(status = status) }
            if (status.hint == NetworkHint.OK && transcript.isEmpty()) {
                transcript += ChatMessage(ChatRole.USER, ChapterTalkLogic.START)
                request()
            }
        }
    }

    fun send(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || !_ui.value.canSend) return false
        transcript += ChatMessage(ChatRole.USER, t)
        _ui.update { it.copy(bubbles = it.bubbles + Bubble(ChatRole.USER, t), skillChange = null) }
        request()
        return true
    }

    /** Resends the current transcript after an error (no new user turn is added). */
    fun retry() {
        if (_ui.value.error == null || _ui.value.typing) return
        request()
    }

    private fun request() {
        val sys = system ?: return
        _ui.update { it.copy(typing = true, streamed = "", error = null) }
        modelCalled = true
        val window = ChapterTalkLogic.window(transcript)
        viewModelScope.launch {
            val result = try {
                graph.ai.complete(sys, window) { partial -> _ui.update { it.copy(streamed = TutorProtocol.streamingText(partial)) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            result.fold(
                onSuccess = { reply -> onReply(reply) },
                onFailure = { e ->
                    _ui.update { it.copy(typing = false, streamed = "", error = e.message?.takeIf { m -> m.isNotBlank() } ?: "The tutor didn't answer") }
                },
            )
        }
    }

    private suspend fun onReply(reply: String) {
        val parsed = TutorProtocol.parse(reply)
        val visible = parsed.visibleText.ifBlank { "…" }
        transcript += ChatMessage(ChatRole.ASSISTANT, visible)
        val (newMap, changes) = ChapterTalkLogic.applyUpdates(_ui.value.skills, parsed.skillUpdates)
        _ui.update {
            it.copy(
                typing = false,
                streamed = "",
                bubbles = it.bubbles + Bubble(ChatRole.ASSISTANT, visible),
                skills = newMap,
                skillChange = if (changes.isEmpty()) it.skillChange else changes.joinToString(" · ") { c -> c.text },
            )
        }
        if (changes.isNotEmpty()) {
            try {
                graph.tutor.saveSkillMap(newMap)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the in-memory map; the next change retries the save.
            }
        }
    }

    /** Saves the session once (in the app scope so it survives leaving the screen). No-op if the model was never called. */
    fun saveSession() {
        if (!modelCalled || saved) return
        saved = true
        val copy = transcript.toList()
        graph.appScope.launch {
            runCatching { graph.tutor.saveSession("CHAPTER_TALK", bookId, chapterIndex, copy) }
        }
    }

    /** Leaving by system back / nav icon saves earlier; this covers the screen being popped any other way. */
    override fun onCleared() {
        saveSession()
    }

    class Factory(private val graph: AppGraph, private val bookId: Long, private val chapterIndex: Int) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = ChapterTalkViewModel(graph, bookId, chapterIndex) as T
    }
}
