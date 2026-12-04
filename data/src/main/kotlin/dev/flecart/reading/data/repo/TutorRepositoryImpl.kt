package dev.flecart.reading.data.repo

import android.content.SharedPreferences
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.db.TutorSessionEntity
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.SkillMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Skill map JSON in SharedPreferences; tutor sessions in the tutor_sessions table. */
class TutorRepositoryImpl(
    private val db: AppDatabase,
    private val prefs: SharedPreferences,
    private val clock: () -> Long = System::currentTimeMillis,
) : TutorRepository {

    override suspend fun skillMap(): SkillMap = withContext(Dispatchers.IO) {
        prefs.getString(KEY_SKILL_MAP, null)
            ?.let { runCatching { skillMapFromJson(it) }.getOrNull() }
            ?.let { mergeWithDefaults(it) }
            ?: DEFAULT_SKILL_MAP
    }

    override suspend fun saveSkillMap(map: SkillMap) = withContext(Dispatchers.IO) {
        prefs.edit().putString(KEY_SKILL_MAP, skillMapToJson(map)).commit()
        Unit
    }

    override suspend fun saveSession(mode: String, bookId: Long?, chapterIndex: Int?, transcript: List<ChatMessage>): Long {
        val now = clock()
        val skills = skillMapToJson(skillMap())
        return db.tutor().insert(
            TutorSessionEntity(mode = mode, bookId = bookId, chapterIndex = chapterIndex, skillMapJson = skills,
                transcriptJson = transcriptToJson(transcript), createdAtMillis = now, updatedAtMillis = now)
        )
    }

    companion object {
        const val PREFS_NAME = "tutor"
        private const val KEY_SKILL_MAP = "skill_map"

        /** HSK 4 -> 5 track subskills (plan Part C), all at level 0. */
        val DEFAULT_SKILL_MAP = SkillMap(
            listOf(
                SkillMap.Skill("vocab_book", "Vocabulary from the current book", 0),
                SkillMap.Skill("aspect_markers", "Aspect markers 了/过/着", 0),
                SkillMap.Skill("complements", "Resultative & directional complements", 0),
                SkillMap.Skill("ba_bei", "把 / 被 constructions", 0),
                SkillMap.Skill("de_measure", "的/得/地 and measure words", 0),
                SkillMap.Skill("connectives", "Connectives (虽然…但是, 既然, 即使)", 0),
                SkillMap.Skill("literary_register", "Literary / 网文 register, chengyu", 0),
                SkillMap.Skill("reading_speed", "Reading comprehension speed", 0),
            )
        )

        /** Keeps stored skills (in stored order) and appends any default skill missing from the stored map. */
        private fun mergeWithDefaults(stored: SkillMap): SkillMap {
            val ids = stored.skills.map { it.id }.toSet()
            return SkillMap(stored.skills + DEFAULT_SKILL_MAP.skills.filter { it.id !in ids })
        }

        fun skillMapToJson(map: SkillMap): String = JSONObject().put(
            "skills",
            JSONArray().apply {
                map.skills.forEach {
                    put(JSONObject().put("id", it.id).put("label", it.label).put("level", it.level).put("evidence", it.evidence))
                }
            },
        ).toString()

        fun skillMapFromJson(json: String): SkillMap {
            val arr = JSONObject(json).getJSONArray("skills")
            return SkillMap((0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                SkillMap.Skill(o.getString("id"), o.optString("label", o.getString("id")),
                    o.optInt("level", 0).coerceIn(0, 5), o.optInt("evidence", 0))
            })
        }

        fun transcriptToJson(messages: List<ChatMessage>): String = JSONArray().apply {
            messages.forEach { put(JSONObject().put("role", it.role.name).put("text", it.text)) }
        }.toString()

        fun transcriptFromJson(json: String): List<ChatMessage> {
            val arr = JSONArray(json)
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                ChatMessage(ChatRole.valueOf(o.getString("role")), o.getString("text"))
            }
        }
    }
}
