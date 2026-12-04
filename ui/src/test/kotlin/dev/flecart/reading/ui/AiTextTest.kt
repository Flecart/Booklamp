package dev.flecart.reading.ui

import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Test

class AiTextTest {
    @Test fun boldBecomesASpan() {
        val t = aiText("**Translation**: he is **cold**.")
        assertEquals("Translation: he is cold.", t.text)
        assertEquals(listOf("Translation", "cold"), t.spanStyles.map { t.text.substring(it.start, it.end) })
        assertEquals(FontWeight.SemiBold, t.spanStyles.first().item.fontWeight)
    }

    @Test fun headingsDroppedBulletsKept() {
        assertEquals("Key words\n- 男主 – male lead", aiText("## Key words\n- 男主 – male lead").text)
    }

    @Test fun unmatchedMarkerWhileStreamingIsHidden() {
        val t = aiText("**Note**: the sentence **lea")
        assertEquals("Note: the sentence lea", t.text)
        assertEquals(1, t.spanStyles.size)
    }

    @Test fun plainTextUnchanged() {
        assertEquals("你好，世界\n\n第二段", aiText("你好，世界\n\n第二段").text)
    }
}
