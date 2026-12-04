package dev.flecart.reading.feature.review

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.flecart.reading.ai.TutorProtocol
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.Card
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.Rating
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

internal enum class Phase { LOADING, ERROR, CARDS, DONE, USE_IT }

/** Per-presentation UI state of the card on screen (kept here so it survives rotation). */
@Immutable
internal data class CardUi(
    val revealed: Boolean = false,
    /** When the card was revealed: the time interval labels are computed for and the review is saved at. */
    val revealedAt: Long = 0L,
    val typed: String = "",
    /** The learner typed something and revealed (checked) it. */
    val checked: Boolean = false,
)

/** Snapshot of the review session for the UI. */
@Immutable
internal data class SessionView(
    val phase: Phase = Phase.LOADING,
    val current: Card? = null,
    val presentation: Int = 0,
    val remaining: Int = 0,
    val progress: Float = 0f,
    val reviewed: Int = 0,
    val again: Int = 0,
    val skipped: Int = 0,
    val busy: Boolean = false,
    /** A rating could not be saved (shown on the card). */
    val error: String? = null,
    /** dueCards failed (Phase.ERROR). */
    val loadError: String? = null,
    val cardUi: CardUi = CardUi(),
    /** Words offered for "use it in a sentence" (empty = no offer). */
    val useItWords: List<String> = emptyList(),
)

internal data class UseItWord(val word: String, val pinyin: String, val definition: String)

/** Outcome of one use-it word: [rating] null means skipped (or ended without a grade). */
internal data class UseItOutcome(val word: String, val rating: Rating?, val finalSentence: String?, val note: String? = null)

@Immutable
internal data class UseItView(
    val loading: Boolean = true,
    val words: List<UseItWord> = emptyList(),
    val index: Int = 0,
    /** null while checking. */
    val status: AiStatus? = null,
    val checking: Boolean = false,
    /** Visible conversation for the current word (assistant turns without the json tail). */
    val transcript: List<ChatMessage> = emptyList(),
    val draft: String = "",
    val busy: Boolean = false,
    val error: String? = null,
    /** The AI graded the current word; [UseItOutcome.rating] is set, or null with a note if it could not be recorded. */
    val result: UseItOutcome? = null,
    /** The grade could not be saved; retry saves it again. */
    val saveFailed: Boolean = false,
    /** MAX_USE_IT_TURNS learner turns without a grade. */
    val turnLimitReached: Boolean = false,
    val outcomes: List<UseItOutcome> = emptyList(),
    val finished: Boolean = false,
) {
    val current: UseItWord? get() = words.getOrNull(index)
    val aiOk: Boolean get() = status?.hint == NetworkHint.OK
    val userTurns: Int get() = transcript.count { it.role == ChatRole.USER }
}

/** Learner turns per word before the conversation is closed without a grade. */
internal const val MAX_USE_IT_TURNS = 6
internal const val USE_IT_WORDS = 3
internal const val LEARNER_LEVEL = "4"
/** Shown when the tutor graded a word but the repository had no production card to apply it to. */
internal const val NOT_SAVED_NOTE = "not saved (no production card)"

/** Drives one review session (due cards, then optional use-it practice). Survives configuration changes. */
internal class ReviewViewModel(private val graph: AppGraph, private val clock: () -> Long) : ViewModel() {
    private var queue: SessionQueue? = null
    private var loadStarted = false
    private var candidatesFetched = false
    /** Raw conversation sent to the AI for the current use-it word (assistant turns keep their json). */
    private var aiHistory: List<ChatMessage> = emptyList()
    private var system: String = ""

    var view by mutableStateOf(SessionView())
        private set
    var useIt by mutableStateOf(UseItView())
        private set
    /** The tutor's reply so far while a use-it request streams ("" otherwise). Written from the network thread. */
    var useItStreamed by mutableStateOf("")
        private set

    // ---- due cards --------------------------------------------------------------------------------

    fun load() {
        if (loadStarted) return
        loadStarted = true
        view = SessionView(phase = Phase.LOADING)
        viewModelScope.launch {
            val due = try {
                graph.cards.dueCards(clock(), SESSION_CAP)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadStarted = false
                view = SessionView(phase = Phase.ERROR, loadError = e.message ?: e.javaClass.simpleName)
                return@launch
            }
            queue = SessionQueue(due)
            publish()
        }
    }

    fun retryLoad() { if (view.phase == Phase.ERROR) load() }

    fun reveal() {
        val ui = view.cardUi
        if (ui.revealed || view.current == null) return
        view = view.copy(cardUi = ui.copy(revealed = true, revealedAt = clock(), checked = ui.typed.isNotBlank()))
    }

    fun updateTyped(text: String) {
        if (view.cardUi.revealed) return
        view = view.copy(cardUi = view.cardUi.copy(typed = text))
    }

    fun rate(rating: Rating) {
        val q = queue ?: return
        val card = q.current ?: return
        val ui = view.cardUi
        if (view.busy || !ui.revealed) return
        view = view.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val answer = ui.typed.takeIf { ui.checked && it.isNotBlank() }
                val updated = graph.cards.review(card.id, rating, ui.revealedAt, answer)
                q.rated(updated, rating == Rating.AGAIN, ui.revealedAt)
                publish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                view = view.copy(busy = false, error = "Could not save the review: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun skip() {
        val q = queue ?: return
        if (view.busy) return
        q.skip()
        publish()
    }

    private fun publish() {
        val q = queue ?: return
        val old = view
        val samePresentation = old.phase == Phase.CARDS && old.presentation == q.presentation
        view = SessionView(
            phase = if (q.current == null) Phase.DONE else Phase.CARDS,
            current = q.current,
            presentation = q.presentation,
            remaining = q.remaining,
            progress = q.progress,
            reviewed = q.reviewed,
            again = q.again,
            skipped = q.skipped,
            cardUi = if (samePresentation) old.cardUi else CardUi(),
            useItWords = old.useItWords,
        )
        if (q.current == null) fetchCandidates()
    }

    private fun fetchCandidates() {
        if (candidatesFetched) return
        candidatesFetched = true
        viewModelScope.launch {
            val words = try {
                graph.cards.useItCandidates(USE_IT_WORDS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            view = view.copy(useItWords = words.take(USE_IT_WORDS))
        }
    }

    // ---- use it in a sentence ---------------------------------------------------------------------

    /** Opens use-it practice (from the done screen). */
    fun startUseIt() {
        val words = view.useItWords
        if (words.isEmpty() || useIt.finished || view.phase != Phase.DONE) return
        view = view.copy(phase = Phase.USE_IT)
        if (useIt.words.isNotEmpty()) {
            // Coming back after "skip AI practice": check the connection again.
            if (!useIt.aiOk && !useIt.checking) checkAi()
            return
        }
        useIt = UseItView(loading = true)
        viewModelScope.launch {
            val dict = try {
                graph.dictionary.lookupMany(words)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyMap()
            }
            val items = words.map { w ->
                val entries = dict[w].orEmpty()
                UseItWord(
                    word = w,
                    pinyin = entries.map { it.pinyin }.filter { it.isNotBlank() }.distinct().joinToString(" / "),
                    definition = entries.flatMap { it.definitions }.distinct().take(4).joinToString("; "),
                )
            }
            useIt = useIt.copy(loading = false, words = items)
            startWord()
            checkAi()
        }
    }

    fun checkAi() {
        if (useIt.checking) return
        useIt = useIt.copy(checking = true, status = null)
        viewModelScope.launch {
            val status = try {
                graph.ai.status()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AiStatus(NetworkHint.OTHER_ERROR, vpnActive = false, probe = null)
            }
            useIt = useIt.copy(checking = false, status = status)
        }
    }

    /** Leaves use-it practice (e.g. "skip AI practice"); back to the done screen. */
    fun leaveUseIt() {
        if (useIt.busy || view.phase != Phase.USE_IT) return
        view = view.copy(phase = Phase.DONE)
    }

    fun updateDraft(text: String) { useIt = useIt.copy(draft = text) }

    fun send() {
        val u = useIt
        val text = u.draft.trim()
        if (text.isEmpty() || u.busy || u.result != null || u.turnLimitReached || !u.aiOk || u.current == null) return
        if (u.error != null && aiHistory.lastOrNull()?.role == ChatRole.USER) return // retry the pending turn instead
        val msg = ChatMessage(ChatRole.USER, text)
        aiHistory = aiHistory + msg
        useIt = u.copy(draft = "", transcript = u.transcript + msg)
        request()
    }

    /** Retries whatever failed last: saving the grade, or the AI request (without re-adding the learner turn). */
    fun retry() {
        val u = useIt
        if (u.busy) return
        if (u.saveFailed && u.result != null) { save(u.result, feedback = lastVisibleReply()); return }
        if (u.error != null && aiHistory.lastOrNull()?.role == ChatRole.USER) request()
    }

    fun skipWord() {
        val u = useIt
        val w = u.current ?: return
        if (u.busy) return
        val outcome = u.result?.takeIf { !u.saveFailed }
            ?: UseItOutcome(w.word, null, null, note = if (u.turnLimitReached) "not graded" else "skipped")
        advance(outcome)
    }

    /** After a graded word: on to the next one. */
    fun nextWord() {
        val u = useIt
        val r = u.result ?: return
        if (u.busy || u.saveFailed) return
        advance(r)
    }

    private fun request() {
        val word = useIt.current ?: return
        useIt = useIt.copy(busy = true, error = null)
        useItStreamed = ""
        val history = aiHistory
        val sys = system
        viewModelScope.launch {
            val reply = try {
                graph.ai.complete(sys, history) { useItStreamed = TutorProtocol.streamingText(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            useItStreamed = ""
            reply.fold(
                onSuccess = { raw ->
                    val parsed = TutorProtocol.parse(raw)
                    aiHistory = aiHistory + ChatMessage(ChatRole.ASSISTANT, raw)
                    val visible = parsed.visibleText.trim()
                    val transcript = if (visible.isEmpty()) useIt.transcript
                    else useIt.transcript + ChatMessage(ChatRole.ASSISTANT, visible)
                    useIt = useIt.copy(transcript = transcript)
                    val graded = parsed.useIt
                    if (graded != null) {
                        val lastLearner = transcript.lastOrNull { it.role == ChatRole.USER }?.text.orEmpty()
                        val outcome = UseItOutcome(word.word, graded.rating, graded.finalSentence.trim().ifEmpty { lastLearner })
                        useIt = useIt.copy(result = outcome)
                        save(outcome, feedback = lastVisibleReply())
                    } else {
                        useIt = useIt.copy(busy = false, turnLimitReached = useIt.userTurns >= MAX_USE_IT_TURNS)
                    }
                },
                onFailure = { e ->
                    useIt = useIt.copy(busy = false, error = "The tutor did not answer: ${e.message ?: e.javaClass.simpleName}")
                },
            )
        }
    }

    private fun save(outcome: UseItOutcome, feedback: String?) {
        val rating = outcome.rating ?: return
        useIt = useIt.copy(busy = true, error = null, saveFailed = false)
        viewModelScope.launch {
            try {
                val saved = graph.cards.recordUseIt(outcome.word, rating, clock(), outcome.finalSentence.orEmpty(), feedback)
                useIt = if (saved != null) useIt.copy(busy = false)
                // No-op in the repository (no MEANING_TO_WORD card, e.g. an older card set): nothing was
                // scheduled or logged, so do not report the grade as saved.
                else useIt.copy(busy = false, result = outcome.copy(rating = null, note = NOT_SAVED_NOTE))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                useIt = useIt.copy(busy = false, saveFailed = true, error = "Could not save the result: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun lastVisibleReply(): String? =
        useIt.transcript.lastOrNull { it.role == ChatRole.ASSISTANT }?.text?.takeIf { it.isNotBlank() }

    private fun advance(outcome: UseItOutcome) {
        val u = useIt
        val transcript = aiHistory
        if (transcript.isNotEmpty()) {
            // Best effort: keep the conversation in the tutor log.
            graph.appScope.launch { runCatching { graph.tutor.saveSession("use_it", null, null, transcript) } }
        }
        val next = u.index + 1
        useIt = u.copy(
            index = next, outcomes = u.outcomes + outcome, finished = next >= u.words.size,
            transcript = emptyList(), draft = "", error = null, result = null, saveFailed = false, turnLimitReached = false,
        )
        startWord()
    }

    private fun startWord() {
        aiHistory = emptyList()
        val w = useIt.current ?: return
        system = TutorProtocol.useItSystem(LEARNER_LEVEL, w.word, w.pinyin, w.definition)
    }
}
