package dev.flecart.reading.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PromptsTest {
    private val placeholder = Regex("""\{\{\s*([A-Za-z0-9_]+)\s*}}""")
    private val comment = Regex("""<!--(.*?)-->""", RegexOption.DOT_MATCHES_ALL)

    private val templates = mapOf(
        "tutor_core" to setOf("level"),
        "chapter_talk" to setOf("chapter_title", "chapter_excerpt", "due_words", "skill_map"),
        "use_it" to setOf("word", "pinyin", "definition"),
        "explain_sentence" to setOf("level", "sentence", "context", "new_words", "learning_words", "names"),
        "chapter_terms" to setOf("book_title", "chapter_title", "chapter_text", "known_terms"),
    )

    @Test fun renderReplacesPlaceholders() {
        assertEquals("你好 Lin, HSK 4 / 4", Prompts.render("你好 {{name}}, HSK {{ level }} / {{level}}", mapOf("name" to "Lin", "level" to "4")))
    }

    @Test fun renderDoesNotReexpandValuesAndHandlesDollar() {
        assertEquals("a {{b}} \$1", Prompts.render("a {{x}} {{y}}", mapOf("x" to "{{b}}", "y" to "\$1")))
    }

    @Test fun renderStripsHtmlComments() {
        assertEquals("body x", Prompts.render("<!-- doc: {{v}} is the value -->\nbody {{v}}", mapOf("v" to "x")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun missingVariableThrows() { Prompts.render("hi {{name}} {{other}}", mapOf("name" to "x")) }

    @Test(expected = IllegalArgumentException::class)
    fun malformedPlaceholderThrows() { Prompts.render("hi {{not valid}}", emptyMap()) }

    @Test(expected = IllegalArgumentException::class)
    fun unknownTemplateThrows() { Prompts.load("does_not_exist") }

    @Test fun everyTemplateDocumentsAndUsesExactlyItsPlaceholders() {
        for ((name, expected) in templates) {
            val raw = Prompts.load(name)
            val doc = comment.find(raw)?.takeIf { raw.trimStart().startsWith("<!--") }
                ?: fail("$name must start with an HTML comment documenting placeholders").let { return }
            val documented = placeholder.findAll(doc.groupValues[1]).map { it.groupValues[1] }.toSet()
            val used = placeholder.findAll(raw.substring(doc.range.last + 1)).map { it.groupValues[1] }.toSet()
            assertEquals("$name documented", expected, documented)
            assertEquals("$name used", expected, used)
        }
    }

    @Test fun everyTemplateRendersAndFailsWhenAVariableIsMissing() {
        for ((name, vars) in templates) {
            val raw = Prompts.load(name)
            val values = vars.associateWith { "<<$it>>" }
            val out = Prompts.render(raw, values)
            assertFalse(name, out.contains("{{"))
            assertFalse(name, out.contains("<!--"))
            vars.forEach { assertTrue("$name contains $it", out.contains("<<$it>>")) }
            for (v in vars) {
                try {
                    Prompts.render(raw, values - v)
                    fail("$name should fail without $v")
                } catch (_: IllegalArgumentException) {
                }
            }
        }
    }

    @Test fun templatesAreUtf8() {
        assertTrue(Prompts.load("tutor_core").contains("书灯"))
        assertTrue(Prompts.load("explain_sentence").contains("网文"))
    }
}
