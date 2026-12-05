package dev.flecart.reading.feature.reader

import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import java.io.File
import java.security.MessageDigest

/**
 * Explanation chats kept on the phone, one small file per sentence and opening question, so a sentence
 * explained once opens with its explanation (no AI call, no VPN). Lives in the cache dir: Android may
 * clear it when storage runs low, which only costs a new request.
 *
 * File format: one turn per line, `ROLE<tab>text`, with `\` and line breaks in the text escaped.
 */
internal class ExplainCache(private val dir: File) {
    fun get(sentence: String, first: String): List<ChatMessage>? = runCatching {
        file(sentence, first).readLines().filter { it.isNotEmpty() }.map { line ->
            val (role, text) = line.split('\t', limit = 2)
            ChatMessage(ChatRole.valueOf(role), unescape(text))
        }
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    fun put(sentence: String, first: String, transcript: List<ChatMessage>) {
        runCatching {
            dir.mkdirs()
            val f = file(sentence, first)
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeText(transcript.joinToString("\n") { "${it.role.name}\t${escape(it.text)}" })
            tmp.renameTo(f)
        }
    }

    private fun file(sentence: String, first: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest("$first\n$sentence".toByteArray())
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
}
