package dev.flecart.reading.feature.reader

import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.Lexicon
import dev.flecart.reading.model.TermKind
import dev.flecart.reading.model.TermSource
import dev.flecart.reading.model.WordStatus
import dev.flecart.reading.text.BookLexicon
import org.junit.Assert.assertEquals
import org.junit.Test

class ExplainChatTest {
    private val dictionary = object : Lexicon {
        private val words = setOf("竟然", "来", "了", "不远万里")
        override val maxWordLength = 4
        override fun contains(word: String) = word in words
        override fun frequencyRank(word: String): Int? = null
    }
    private val lexicon = BookLexicon(
        dictionary,
        listOf(
            BookTerm("越之恒", TermKind.NAME, TermSource.MINED),
            BookTerm("千里迢迢", TermKind.IDIOM, TermSource.AI),
        ),
    )

    @Test fun sentenceWordsSplitsNamesNewAndLearning() {
        val words = listOf("越之恒", "竟然", "千里迢迢", "来", "了", "这", "越之恒")
        val statuses = mapOf("来" to WordStatus.LEARNING, "了" to WordStatus.KNOWN)
        val w = sentenceWords(words, statuses, lexicon)
        assertEquals(listOf("越之恒"), w.names)
        // 这 is not in the lexicon (single-char fallback): not offered as a new word.
        assertEquals(listOf("竟然", "千里迢迢"), w.new)
        assertEquals(listOf("来"), w.learning)
    }

    private fun turns(n: Int) = List(n) { ChatMessage(if (it % 2 == 0) ChatRole.USER else ChatRole.ASSISTANT, "m$it") }

    @Test fun explainWindowKeepsShortChatsWhole() {
        val t = turns(5)
        assertEquals(t, explainWindow(t, max = 6))
    }

    @Test fun explainWindowKeepsTheExplanationAndTheLatestTurns() {
        val t = turns(11) // m0..m10, ends with a user turn
        val w = explainWindow(t, max = 6)
        // The first exchange, then the latest turns from a user turn on.
        assertEquals(listOf("m0", "m1", "m8", "m9", "m10"), w.map { it.text })
        assertEquals(ChatRole.USER, w[2].role)
    }
}
