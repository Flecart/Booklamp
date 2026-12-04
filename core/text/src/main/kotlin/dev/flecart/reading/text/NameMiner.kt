package dev.flecart.reading.text

import dev.flecart.reading.model.BookTerm
import dev.flecart.reading.model.Lexicon
import dev.flecart.reading.model.TermKind
import dev.flecart.reading.model.TermSource
import kotlin.math.ceil

/**
 * Offline mining of a book's recurring names (people, places, sects) that the dictionary lacks, so the
 * segmenter stops splitting 越之恒 into 越|之|恒.
 *
 * Precision matters far more than recall: a mined term is merged into one token everywhere in the book
 * and the learner has no way to undo it. Anything missed here is left to the AI chapter pass. A string
 * of 2-4 CJK characters becomes a term only if all of these hold:
 * - it recurs: at least [MIN_COUNT] times in at least 2 chapters (or in the only chapter);
 * - it is not a dictionary word (those already segment as one token);
 * - it has a name-like shape ([classify]): a surname plus a given name, or a place/group suffix
 *   (府, 城, 宗, ...) after at least two characters that are not an everyday word;
 * - it contains no function characters (的, 了, 他, 这, ...) and has varied neighbours on both sides;
 * - it is maximal: no one-character extension accounts for most of its occurrences (之恒 inside 越之恒);
 * - it is not an overrun: no part of it is a common word glued to a string that mostly occurs
 *   without it (越之恒道, 对越之恒, 湛小姐).
 *
 * Counting is a-priori pruned (an n-gram is counted only if both of its (n-1)-grams are frequent), so
 * memory stays proportional to the frequent n-grams of the book rather than to all of them.
 */
object NameMiner {
    /** Fewest occurrences for a term; two-character names, the riskiest shape, need [MIN_COUNT_SHORT_NAME]. */
    const val MIN_COUNT = 5
    const val MIN_COUNT_SHORT_NAME = 10

    /** Returns the mined terms (source [TermSource.MINED], no pinyin or gloss), most frequent first. */
    fun mine(chapters: List<String>, lexicon: Lexicon): List<BookTerm> {
        val runs = chapters.map(::cjkRuns)
        val grams = countGrams(runs)
        val minChapters = minOf(MIN_CHAPTERS, chapters.size)
        val candidates = HashMap<String, TermKind>()
        for ((text, gram) in grams) {
            val length = text.codePointCount(0, text.length)
            if (length < MIN_LENGTH || length > MAX_LENGTH) continue
            if (gram.count < MIN_COUNT || gram.chapters < minChapters || lexicon.contains(text)) continue
            val kind = classify(text, lexicon) ?: continue
            if (kind == TermKind.NAME && length == 2 && gram.count < MIN_COUNT_SHORT_NAME) continue
            candidates[text] = kind
        }
        val neighbours = neighbours(runs, candidates.keys)
        return candidates
            .filter { (text, kind) ->
                val n = neighbours.getValue(text)
                n.left.size >= MIN_NEIGHBOURS && n.right.size >= MIN_NEIGHBOURS &&
                    !isFragment(text, n, grams) && !isOverrun(text, kind, grams, lexicon)
            }
            .map { (text, kind) -> BookTerm(text, kind, TermSource.MINED) }
            .sortedWith(compareByDescending<BookTerm> { grams.getValue(it.text).count }.thenBy { it.text })
    }

    /**
     * The term kind suggested by the string's shape, or null if it does not look like a name.
     * Function characters are allowed only as a place/group suffix (e.g. 门 in a sect name).
     */
    private fun classify(text: String, lexicon: Lexicon): TermKind? {
        if (text.first() in EDGE_STOP || text.last() in EDGE_STOP) return null
        val cps = text.codePoints().toArray()
        val first = cps.first()
        val last = cps.last()
        val kind = when {
            last in PLACE_SUFFIXES && cps.size >= 3 -> TermKind.PLACE
            cps.size == 2 && first in SURNAMES && last == '府'.code -> TermKind.PLACE   // a family's residence: 越府
            last in GROUP_SUFFIXES && cps.size >= 3 -> TermKind.GROUP
            last in KINSHIP_AND_TITLES -> null                                           // 湛小姐, 段师姐, 阿姊
            COMPOUND_SURNAMES.any { text.startsWith(it) } && cps.size >= 3 -> TermKind.NAME
            cps.size == 2 && (first == '阿'.code || (first in SURNAMES && isRare(last, lexicon))) -> TermKind.NAME
            // The given name must not be an everyday word: 段 + 师姐 is a title, 裴 + 玉京 a name.
            cps.size == 3 && first in SURNAMES && lexicon.frequencyRank(text.substring(text.offsetByCodePoints(0, 1))) == null ->
                TermKind.NAME
            else -> null
        }
        val body = if (kind == TermKind.NAME) cps else cps.copyOf(cps.size - 1)
        if (kind == null || body.any { it in FUNCTION_CHARS }) return null
        // An everyday word plus a suffix character is a phrase (可能会, 房间门), not a place or group.
        if (kind != TermKind.NAME && body.size >= 2 && isEveryday(String(body, 0, body.size), lexicon)) return null
        // A surname plus a dictionary word is a person by title (柯 + 掌门), not a place or group.
        if (kind != TermKind.NAME && cps.size >= 3 && first in SURNAMES && lexicon.frequencyRank(String(cps, 1, cps.size - 1)) != null) return null
        return kind
    }

    /** Most occurrences of [text] are inside one longer string (之恒 inside 越之恒): keep only that one. */
    private fun isFragment(text: String, n: Neighbours, grams: Map<String, Gram>): Boolean {
        val threshold = grams.getValue(text).count * FRAGMENT_SHARE
        return n.right.any { cp -> cp != EDGE && (grams[text + cp.toChars()]?.count ?: 0) >= threshold } ||
            n.left.any { cp -> cp != EDGE && (grams[cp.toChars() + text]?.count ?: 0) >= threshold }
    }

    /**
     * [text] = part + rest where part is a common word and rest mostly occurs without it, e.g. 越之恒 + 道,
     * 对 + 越之恒 or 湛 + 小姐. A place or group suffix is never such a rest, and it is such a part after a
     * body of 2+ characters: 柯远舟 + 府 is a name plus a house, while 彻天 + 府 (彻天 only occurs there) is a place.
     */
    private fun isOverrun(text: String, kind: TermKind, grams: Map<String, Gram>, lexicon: Lexicon): Boolean {
        val count = grams.getValue(text).count
        val suffix = if (kind == TermKind.NAME) null else text.substring(text.offsetByCodePoints(text.length, -1))
        var split = text.offsetByCodePoints(0, 1)
        while (split < text.length) {
            val head = text.substring(0, split)
            val tail = text.substring(split)
            for ((part, rest) in listOf(head to tail, tail to head)) {
                val attached = if (part == suffix) rest.codePointCount(0, rest.length) >= 2 else isCommonWord(part, lexicon)
                if (rest == suffix || !attached) continue
                if (count < OVERRUN_SHARE * (grams[rest]?.count ?: 0)) return true
            }
            split = text.offsetByCodePoints(split, 1)
        }
        return false
    }

    /** A word that freely attaches to names: a very common single character, or any ranked dictionary word. */
    private fun isCommonWord(word: String, lexicon: Lexicon): Boolean {
        val rank = lexicon.frequencyRank(word) ?: return false
        return word.codePointCount(0, word.length) > 1 || rank <= COMMON_CHAR_RANK
    }

    private fun isEveryday(word: String, lexicon: Lexicon): Boolean =
        (lexicon.frequencyRank(word) ?: Int.MAX_VALUE) <= EVERYDAY_WORD_RANK

    private fun isRare(cp: Int, lexicon: Lexicon): Boolean =
        (lexicon.frequencyRank(cp.toChars()) ?: Int.MAX_VALUE) > RARE_GIVEN_NAME_RANK

    /** A maximal run of CJK characters, with its code-point boundaries (char offsets, size = length + 1). */
    private class Run(val text: String) {
        val bounds: IntArray = IntArray(text.codePointCount(0, text.length) + 1).also { b ->
            for (i in 1 until b.size) b[i] = text.offsetByCodePoints(b[i - 1], 1)
        }
        val length get() = bounds.size - 1
        fun gram(start: Int, n: Int): String = text.substring(bounds[start], bounds[start + n])
        fun codePointAt(i: Int): Int = text.codePointAt(bounds[i])
    }

    private class Gram(var count: Int = 0, var chapters: Int = 0, var lastChapter: Int = -1)

    private class Neighbours {
        val left = HashSet<Int>()
        val right = HashSet<Int>()
    }

    private fun cjkRuns(chapter: String): List<Run> {
        val runs = ArrayList<Run>()
        var i = 0
        while (i < chapter.length) {
            if (!CharKind.isCjk(chapter.codePointAt(i))) {
                i += Character.charCount(chapter.codePointAt(i))
                continue
            }
            var j = i
            while (j < chapter.length && CharKind.isCjk(chapter.codePointAt(j))) j += Character.charCount(chapter.codePointAt(j))
            runs += Run(chapter.substring(i, j))
            i = j
        }
        return runs
    }

    /**
     * Counts 1..[MAX_LENGTH]+1 grams (one longer than a term, for [isFragment]) per book and per chapter.
     * Grams seen fewer than [KEEP_COUNT] times are dropped after each level; longer grams are only counted
     * where both shorter grams inside them survived, which keeps every count that the filters can use.
     */
    private fun countGrams(runs: List<List<Run>>): Map<String, Gram> {
        val all = HashMap<String, Gram>()
        // frequent[c][r][i]: the gram of the previous level starting at position i of run r in chapter c survived.
        var frequent = runs.map { chapter -> chapter.map { BooleanArray(it.length) { true } } }
        for (n in 1..MAX_LENGTH + 1) {
            val level = HashMap<String, Gram>()
            runs.forEachIndexed { c, chapter ->
                chapter.forEachIndexed { r, run ->
                    val prev = frequent[c][r]
                    for (i in 0..run.length - n) {
                        if (n > 1 && !(prev[i] && prev[i + 1])) continue
                        val gram = level.getOrPut(run.gram(i, n)) { Gram() }
                        gram.count++
                        if (gram.lastChapter != c) { gram.chapters++; gram.lastChapter = c }
                    }
                }
            }
            level.values.removeAll { it.count < KEEP_COUNT }
            all += level
            if (n > MAX_LENGTH) break
            frequent = runs.mapIndexed { c, chapter ->
                chapter.mapIndexed { r, run ->
                    val prev = frequent[c][r]
                    BooleanArray(maxOf(0, run.length - n + 1)) { i ->
                        (n == 1 || (prev[i] && prev[i + 1])) && run.gram(i, n) in level
                    }
                }
            }
        }
        return all
    }

    /** Distinct characters (or [EDGE] at a run boundary) seen right before and after each of [texts]. */
    private fun neighbours(runs: List<List<Run>>, texts: Set<String>): Map<String, Neighbours> {
        val result = texts.associateWith { Neighbours() }
        for (run in runs.flatten()) {
            for (n in MIN_LENGTH..MAX_LENGTH) {
                for (i in 0..run.length - n) {
                    val nb = result[run.gram(i, n)] ?: continue
                    nb.left += if (i > 0) run.codePointAt(i - 1) else EDGE
                    nb.right += if (i + n < run.length) run.codePointAt(i + n) else EDGE
                }
            }
        }
        return result
    }

    private fun Int.toChars(): String = String(Character.toChars(this))

    private fun cpSet(chars: String): Set<Int> = chars.codePoints().toArray().toHashSet()

    private const val MIN_LENGTH = 2
    private const val MAX_LENGTH = 4
    private const val MIN_CHAPTERS = 2
    private const val MIN_NEIGHBOURS = 3
    /** An extension holding this share of a string's occurrences makes the string a fragment. */
    private const val FRAGMENT_SHARE = 0.7
    /** A term must account for at least this share of its rest's occurrences, see [isOverrun]. */
    private const val OVERRUN_SHARE = 0.5
    /** Lowest count any filter can ask about: fragment checks look at extensions of [MIN_COUNT]-grams. */
    private val KEEP_COUNT = ceil(MIN_COUNT * FRAGMENT_SHARE).toInt()
    /** Single characters at least this frequent (e.g. 道 36, 山 294) attach freely to names. */
    private const val COMMON_CHAR_RANK = 300
    /** A place or group name never starts with a word this frequent (可能 before 会, 房间 before 门). */
    private const val EVERYDAY_WORD_RANK = 5000
    /** The given name of a two-character name must be rarer than this (淮, 蕊: yes; 主, 城: no). */
    private const val RARE_GIVEN_NAME_RANK = 2000
    private const val EDGE = -1

    /** Never at either edge of a term. */
    private const val EDGE_STOP = "的了是在不也就都和与着过"
    private val FUNCTION_CHARS = cpSet(
        "的了着过是在不没也就都和与把被让给对向从往说道问笑看听想吗呢吧啊呀哦么什这那哪谁些个一我你您他她它们自己得地很又还才却便",
    )
    private val PLACE_SUFFIXES = cpSet("府城山国谷殿阁州郡县镇村峰岛宫楼关岭湖河江海洲境域台院寺庙观")
    private val GROUP_SUFFIXES = cpSet("宗门派帮教盟族会")
    private val KINSHIP_AND_TITLES = cpSet("主姐姊兄弟妹哥爷爹娘妈婆公叔伯婶嫂")
    private val COMPOUND_SURNAMES = listOf(
        "欧阳", "上官", "司马", "诸葛", "慕容", "东方", "皇甫", "尉迟", "公孙", "令狐", "长孙", "宇文",
        "司徒", "夏侯", "独孤", "南宫", "西门", "百里", "端木", "轩辕", "呼延", "钟离", "澹台", "太史", "闻人",
    )
    /** Single-character surnames from the Hundred Family Surnames, minus ones that are mostly everyday words (和, 时, 明, ...). */
    private val SURNAMES = cpSet(
        "赵钱孙李周吴郑王冯陈褚卫蒋沈韩杨朱秦尤许何吕施张孔曹严华金魏陶姜戚谢邹喻柏窦章云苏潘葛奚范彭郎鲁韦昌马苗" +
            "凤花方俞任袁柳酆鲍史唐费廉岑薛雷贺倪汤滕殷罗毕郝邬傅皮卞齐康伍余元卜顾孟黄穆萧尹姚邵湛汪祁毛禹狄米贝臧" +
            "伏戴谈宋茅庞熊纪舒屈项祝董梁杜阮蓝闵席季麻强贾娄危江童颜郭梅盛林刁钟徐邱骆高夏蔡田樊胡凌霍虞万柯昝管卢" +
            "莫房裘缪宗丁宣贲邓郁单杭洪包诸左石崔吉钮龚程嵇邢滑裴陆荣翁荀羊惠甄曲封芮羿储靳汲邴糜松井段富巫乌焦巴弓" +
            "牧隗谷车侯宓蓬郗班仰秋仲伊宫宁仇栾暴甘厉戎祖武符刘景詹束龙叶幸司韶郜黎蓟薄印宿白怀蒲邰鄂索咸籍赖卓蔺屠" +
            "蒙池乔胥苍双闻莘党翟谭贡劳逄姬申扶堵冉宰郦雍璩桑桂濮牛寿扈燕冀郏浦尚温庄晏柴瞿阎慕连茹习宦艾鱼容古易慎" +
            "戈廖庾暨居衡步耿弘匡文寇禄阙欧殳沃蔚越夔隆巩厍聂晁勾敖融冷訾辛阚简饶曾沙乜鞠丰巢蒯荆竺权逯桓晋楚闫",
    )
}
