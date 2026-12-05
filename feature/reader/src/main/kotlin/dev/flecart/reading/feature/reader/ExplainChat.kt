package dev.flecart.reading.feature.reader

import dev.flecart.reading.ai.TutorProtocol
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.text.BookLexicon
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** First message of a plain "explain this sentence" chat; not shown in the sheet. */
internal const val EXPLAIN_START = "请解释这句话"

/** First message when the learner asks the AI about one word of the sentence. */
internal fun askAboutWord(word: String) = "这里的「$word」是什么意思？怎么用？"

/** A quick follow-up chip: [label] on the chip, [message] sent as the learner's turn. */
internal class QuickAsk(val label: String, val message: String)

internal val QUICK_ASKS = listOf(
    QuickAsk("简单点 Simpler", "简单点：请用更简单的话再说一遍。"),
    QuickAsk("多举例 More examples", "多举例：请用这里的重点词或结构再举两三个例子。"),
    QuickAsk("为什么 Why?", "为什么这里这么说？"),
    QuickAsk("考考我 Quiz me", "考考我：就这句话问我一个小问题。"),
    // The prompt (explain_sentence.md) gives the full word-by-word breakdown only for 全部解释.
    QuickAsk("全部解释 Explain every word", "全部解释：请把这句话逐词解释一遍。"),
)

/** A sentence's words as the explain prompt wants them (see [TutorProtocol.explainChatSystem]). */
internal data class SentenceWords(val new: List<String>, val learning: List<String>, val names: List<String>)

/**
 * Sorts a sentence's word tokens: book names apart (they are not vocabulary), NEW lexicon words (not the
 * segmenter's single-char fallback for text the lexicon lacks), and LEARNING words. Known and ignored
 * words are left out.
 */
internal fun sentenceWords(words: List<String>, statuses: Map<String, WordStatus>, lexicon: BookLexicon): SentenceWords {
    val (names, vocabulary) = words.distinct().partition { lexicon.isName(it) }
    return SentenceWords(
        new = vocabulary.filter { (statuses[it] ?: WordStatus.NEW) == WordStatus.NEW && lexicon.contains(it) },
        learning = vocabulary.filter { statuses[it] == WordStatus.LEARNING },
        names = names,
    )
}

private const val MAX_HISTORY = 12

/**
 * The turns sent to the model: everything while short; later the first exchange (the explanation the
 * follow-ups refer to) plus the latest turns, starting with a user turn.
 */
internal fun explainWindow(transcript: List<ChatMessage>, max: Int = MAX_HISTORY): List<ChatMessage> {
    if (transcript.size <= max) return transcript
    return transcript.take(2) + transcript.takeLast(max - 2).dropWhile { it.role != ChatRole.USER }
}

internal data class ExplainUi(
    /** Probing the AI before the first message. */
    val checking: Boolean = false,
    /** Set when the AI is unreachable (VPN off, not configured…): shown as the AI banner. */
    val unavailable: AiStatus? = null,
    /** Every turn so far, alternating user / assistant. */
    val transcript: List<ChatMessage> = emptyList(),
    /** The reply so far while one is in flight (protocol fences hidden), else null. */
    val streamed: String? = null,
    val error: String? = null,
) {
    val started get() = checking || unavailable != null || error != null || transcript.isNotEmpty()
    val canSend get() = transcript.lastOrNull()?.role == ChatRole.ASSISTANT && streamed == null
}

/**
 * The explain-sentence chat. [start] probes the AI and sends [first]; [send] adds follow-ups. Replies
 * stream into [ui]: the gateway calls back on a background thread, and a StateFlow is safe to update there.
 * [system] builds the system prompt once, for the first request. A [saved] transcript (from an earlier
 * visit) is shown as is and can be followed up; [onReply] gets the transcript after every answer.
 */
internal class ExplainChat(
    private val graph: AppGraph,
    private val scope: CoroutineScope,
    private val first: String,
    saved: List<ChatMessage>? = null,
    private val onReply: (List<ChatMessage>) -> Unit = {},
    private val system: suspend () -> String,
) {
    private val _ui = MutableStateFlow(ExplainUi(transcript = saved.orEmpty()))
    val ui: StateFlow<ExplainUi> = _ui.asStateFlow()
    private var systemPrompt: String? = null

    /** Checks that the AI is reachable, then sends [first]. Also the retry of the AI banner. */
    fun start() {
        if (_ui.value.checking || _ui.value.transcript.isNotEmpty()) return
        _ui.update { it.copy(checking = true, unavailable = null, error = null) }
        scope.launch {
            val status = try {
                graph.ai.status()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(checking = false, error = e.message ?: e::class.java.simpleName) }
                return@launch
            }
            if (status.hint != NetworkHint.OK) {
                _ui.update { it.copy(checking = false, unavailable = status) }
                return@launch
            }
            _ui.update { it.copy(checking = false, transcript = listOf(ChatMessage(ChatRole.USER, first))) }
            request()
        }
    }

    /** Sends a follow-up; false (and nothing sent) if [text] is blank or a reply is still pending. */
    fun send(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || !_ui.value.canSend) return false
        _ui.update { it.copy(transcript = it.transcript + ChatMessage(ChatRole.USER, t)) }
        request()
        return true
    }

    /** After an error: re-sends the unanswered turn, or starts over if the first probe failed. */
    fun retry() {
        val ui = _ui.value
        if (ui.error == null || ui.streamed != null) return
        if (ui.transcript.isEmpty()) start() else request()
    }

    private fun request() {
        _ui.update { it.copy(streamed = "", error = null) }
        val turns = _ui.value.transcript.size
        scope.launch {
            val result = try {
                val sys = systemPrompt ?: system().also { systemPrompt = it }
                graph.ai.complete(sys, explainWindow(_ui.value.transcript)) { partial ->
                    // Ignore a late partial: the reply was already settled, or it belongs to an earlier turn.
                    _ui.update {
                        if (it.streamed == null || it.transcript.size != turns) it
                        else it.copy(streamed = TutorProtocol.streamingText(partial))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            _ui.update { ui ->
                result.fold(
                    onSuccess = { reply ->
                        val text = TutorProtocol.parse(reply).visibleText.ifBlank { "…" }
                        ui.copy(streamed = null, transcript = ui.transcript + ChatMessage(ChatRole.ASSISTANT, text))
                    },
                    onFailure = { e -> ui.copy(streamed = null, error = e.message ?: e::class.java.simpleName) },
                )
            }
            if (result.isSuccess) onReply(_ui.value.transcript)
        }
    }
}
