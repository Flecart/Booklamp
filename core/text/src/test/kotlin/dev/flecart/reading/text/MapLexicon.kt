package dev.flecart.reading.text

import dev.flecart.reading.model.Lexicon

/** In-memory lexicon for tests: word -> frequency rank (null = in lexicon but unranked). */
class MapLexicon(private val ranks: Map<String, Int?>) : Lexicon {
    constructor(vararg words: String) : this(words.withIndex().associate { it.value to it.index + 1 })

    override val maxWordLength: Int = ranks.keys.maxOfOrNull { it.codePointCount(0, it.length) } ?: 1
    override fun contains(word: String): Boolean = word in ranks
    override fun frequencyRank(word: String): Int? = ranks[word]

    companion object {
        /** Loads "word<TAB>rank" lines (rank may be empty); '#' lines are comments. */
        fun fromTsvResource(name: String): MapLexicon {
            val stream = MapLexicon::class.java.classLoader.getResourceAsStream(name)
                ?: error("missing test resource $name")
            val map = HashMap<String, Int?>()
            stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    if (line.isBlank() || line.startsWith("#")) continue
                    val parts = line.split('\t')
                    map[parts[0]] = parts.getOrNull(1)?.toIntOrNull()
                }
            }
            return MapLexicon(map)
        }
    }
}
