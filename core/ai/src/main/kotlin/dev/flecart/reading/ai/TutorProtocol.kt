package dev.flecart.reading.ai

import dev.flecart.reading.model.Rating
import dev.flecart.reading.model.SkillMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Parses the machine-readable tail of tutor replies (see prompts/chapter_talk.md and prompts/use_it.md).
 *
 * The tutor ends some messages with one or more fenced ```json blocks:
 *  - `{"skill_updates":[{"id":"aspect","level":3,"evidence":"..."}]}` (chapter talk)
 *  - `{"rating":"GOOD","final_sentence":"..."}` (use it)
 * Only trailing blocks are considered (nothing but whitespace or other recognised blocks after them),
 * so json in the middle of a message is left alone. Recognised blocks are removed from [Parsed.visibleText];
 * scanning stops at the first malformed or unrecognised block from the end, which stays visible.
 * If several `rating` blocks are present, the last one wins.
 */
object TutorProtocol {
    data class SkillUpdate(val id: String, val level: Int, val evidence: String)
    data class UseItResult(val rating: Rating, val finalSentence: String)
    data class Parsed(
        val visibleText: String,
        val skillUpdates: List<SkillUpdate> = emptyList(),
        val useIt: UseItResult? = null,
    )

    private const val FENCE = "```"
    private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * What to show while a reply is still streaming: everything before the first ```json fence (the
     * protocol blocks come last), without a half-typed fence. Use [parse] on the final text.
     */
    fun streamingText(partial: String): String {
        val fence = partial.indexOf(FENCE + "json", ignoreCase = true)
        return (if (fence >= 0) partial.substring(0, fence) else partial).trimEnd().trimEnd('`').trimEnd()
    }

    fun parse(reply: String): Parsed {
        var rest = reply.trimEnd()
        val updates = mutableListOf<SkillUpdate>()
        var useIt: UseItResult? = null
        // Peel recognised fenced json blocks off the end, last first; stop at anything else.
        while (rest.endsWith(FENCE)) {
            val close = rest.length - FENCE.length
            val open = rest.lastIndexOf(FENCE, close - 1)
            if (open < 0) break
            val headerEnd = rest.indexOf('\n', open)
            if (headerEnd < 0 || headerEnd > close) break
            val lang = rest.substring(open + FENCE.length, headerEnd).trim()
            if (lang.isNotEmpty() && !lang.equals("json", ignoreCase = true)) break
            val obj = runCatching { JSON.parseToJsonElement(rest.substring(headerEnd + 1, close)) as? JsonObject }.getOrNull()
                ?: break
            val blockUpdates = obj.parseSkillUpdates()
            val blockUseIt = obj.parseUseIt()
            if (blockUpdates == null && blockUseIt == null) break
            blockUpdates?.let { updates.addAll(0, it) }
            if (blockUseIt != null && useIt == null) useIt = blockUseIt
            rest = rest.substring(0, open).trimEnd()
        }
        return Parsed(rest, updates, useIt)
    }

    private fun JsonObject.parseSkillUpdates(): List<SkillUpdate>? {
        val arr = this["skill_updates"] as? JsonArray ?: return null
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val level = (o["level"] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
                ?: return@mapNotNull null
            val evidence = (o["evidence"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            SkillUpdate(id, level.coerceIn(0, 5), evidence)
        }
    }

    private fun JsonObject.parseUseIt(): UseItResult? {
        val ratingName = (this["rating"] as? JsonPrimitive)?.contentOrNull ?: return null
        val rating = Rating.entries.firstOrNull { it.name.equals(ratingName.trim(), ignoreCase = true) } ?: return null
        val sentence = this["final_sentence"]?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        return UseItResult(rating, sentence)
    }

    /** Initial skill map; ids match the subskill list in prompts/tutor_core.md. */
    val DEFAULT_SKILL_MAP = SkillMap(
        listOf(
            SkillMap.Skill("vocab", "Book vocabulary 词汇", 0),
            SkillMap.Skill("aspect", "Aspect 了/过/着", 0),
            SkillMap.Skill("complements", "Complements 补语", 0),
            SkillMap.Skill("ba_bei", "把 / 被", 0),
            SkillMap.Skill("de_measure", "的/得/地 + measure words", 0),
            SkillMap.Skill("connectives", "Connectives 关联词", 0),
            SkillMap.Skill("register", "网文 register / 成语", 0),
            SkillMap.Skill("comprehension", "Reading comprehension 阅读", 0),
        ),
    )

    /** Names of the prompt templates in resources/prompts. */
    const val TUTOR_CORE = "tutor_core"
    const val CHAPTER_TALK = "chapter_talk"
    const val USE_IT = "use_it"
    const val EXPLAIN_SENTENCE = "explain_sentence"

    /** System prompt for chapter talk: tutor_core + chapter_talk. */
    fun chapterTalkSystem(level: String, chapterTitle: String, chapterExcerpt: String, dueWords: String, skillMapJson: String): String =
        Prompts.render(Prompts.load(TUTOR_CORE), mapOf("level" to level)) + "\n" +
            Prompts.render(
                Prompts.load(CHAPTER_TALK),
                mapOf(
                    "chapter_title" to chapterTitle,
                    "chapter_excerpt" to chapterExcerpt,
                    "due_words" to dueWords,
                    "skill_map" to skillMapJson,
                ),
            )

    /** System prompt for the use-it exercise: tutor_core + use_it. */
    fun useItSystem(level: String, word: String, pinyin: String, definition: String): String =
        Prompts.render(Prompts.load(TUTOR_CORE), mapOf("level" to level)) + "\n" +
            Prompts.render(Prompts.load(USE_IT), mapOf("word" to word, "pinyin" to pinyin, "definition" to definition))

    /** [explainChatSystem] when nothing is known about the learner's words in the sentence. */
    fun explainSentenceSystem(sentence: String, context: String): String =
        explainChatSystem(sentence, context, newWords = emptyList(), learningWords = emptyList(), names = emptyList())

    /**
     * System prompt for the explain-sentence chat (standalone, no tutor_core). The model gives a translation
     * plus only the few words that matter for this learner, so it is told which words of the sentence are
     * [newWords] / [learningWords]; [names] (book characters, places, sects) are listed so they are not
     * glossed as vocabulary. The first user turn asks for the explanation; later turns are follow-ups.
     */
    fun explainChatSystem(
        sentence: String,
        context: String,
        newWords: List<String>,
        learningWords: List<String>,
        names: List<String>,
        level: String = "4",
    ): String = Prompts.render(
        Prompts.load(EXPLAIN_SENTENCE),
        mapOf(
            "level" to level,
            "sentence" to sentence,
            "context" to context,
            "new_words" to wordList(newWords),
            "learning_words" to wordList(learningWords),
            "names" to wordList(names),
        ),
    )

    private fun wordList(words: List<String>) = words.joinToString("、").ifEmpty { "(none)" }
}
