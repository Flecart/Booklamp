package dev.flecart.reading.feature.reader

import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import java.io.File
import java.security.MessageDigest

/** A saved AI chat: what was asked ([selection], to reopen it), when it was last answered, and its turns. */
internal data class PastChat(val selection: SentenceSelection, val time: Long, val transcript: List<ChatMessage>) {
    /** The word asked about, or null for a whole-sentence explanation. */
    val word: String? get() = selection.word

    /** About [w]: asked about it, or its sentence contains it. */
    fun mentions(w: String) = word == w || w in selection.words
}

/**
 * AI chats kept on the phone, one small file per sentence and opening question, so a sentence explained once
 * opens with its explanation (no AI call, no VPN), and past chats can be listed per word or sentence.
 * [legacy] is the 0.2.5 cache dir (turns only); a chat found there is still opened.
 *
 * File format: one line per field or turn, `KEY<tab>text`, with `\` and line breaks in the text escaped.
 * Keys: SENTENCE, PARAGRAPH, WORDS (separated by [SEP]), WORD, QUESTION, then a ChatRole name per turn.
 */
internal class ExplainCache(private val dir: File, private val legacy: File? = null) {
    fun get(selection: SentenceSelection): List<ChatMessage>? {
        read(file(dir, selection))?.transcript?.takeIf { it.isNotEmpty() }?.let { return it }
        // A 0.2.5 chat: moved here, with its question, so it is listed from now on.
        val old = legacy?.let { read(file(it, selection)) }?.transcript?.takeIf { it.isNotEmpty() } ?: return null
        put(selection, old)
        return old
    }

    fun put(selection: SentenceSelection, transcript: List<ChatMessage>) {
        runCatching {
            dir.mkdirs()
            val f = file(dir, selection)
            val tmp = File(dir, f.name + ".tmp")
            val lines = buildList {
                add("SENTENCE" to selection.sentence)
                add("PARAGRAPH" to selection.paragraph)
                add("WORDS" to selection.words.joinToString(SEP))
                selection.word?.let { add("WORD" to it) }
                selection.question?.let { add("QUESTION" to it) }
                transcript.forEach { add(it.role.name to it.text) }
            }
            tmp.writeText(lines.joinToString("\n") { (k, v) -> "$k\t${escape(v)}" })
            tmp.renameTo(f)
        }
    }

    /** Every saved chat with its question, newest first. Reads the files: call off the main thread. */
    fun all(): List<PastChat> =
        dir.listFiles { f -> f.name.endsWith(".txt") }.orEmpty()
            .mapNotNull { read(it)?.takeIf { c -> c.selection.sentence.isNotEmpty() && c.transcript.isNotEmpty() } }
            .sortedByDescending { it.time }

    private fun read(f: File): PastChat? = runCatching {
        val fields = HashMap<String, String>()
        val turns = ArrayList<ChatMessage>()
        f.readLines().filter { it.isNotEmpty() }.forEach { line ->
            val (key, raw) = line.split('\t', limit = 2)
            val text = unescape(raw)
            val role = ChatRole.entries.firstOrNull { it.name == key }
            if (role != null) turns += ChatMessage(role, text) else fields[key] = text
        }
        val selection = SentenceSelection(
            sentence = fields["SENTENCE"].orEmpty(),
            paragraph = fields["PARAGRAPH"].orEmpty(),
            words = fields["WORDS"]?.split(SEP)?.filter { it.isNotEmpty() }.orEmpty(),
            question = fields["QUESTION"],
            word = fields["WORD"],
        )
        PastChat(selection, f.lastModified(), turns)
    }.getOrNull()

    private fun file(dir: File, selection: SentenceSelection): File {
        val first = selection.question ?: EXPLAIN_START
        val digest = MessageDigest.getInstance("SHA-256").digest("$first\n${selection.sentence}".toByteArray())
        return File(dir, digest.joinToString("") { "%02x".format(it) } + ".txt")
    }

    private fun escape(s: String) = s.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "")

    private fun unescape(s: String) = buildString {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                append(if (s[i + 1] == 'n') '\n' else s[i + 1])
                i += 2
            } else {
                append(c)
                i++
            }
        }
    }

    private companion object {
        const val SEP = "\u001f"
    }
}
