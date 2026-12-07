package dev.flecart.reading.data

import dev.flecart.reading.data.repo.AiGatewayImpl
import dev.flecart.reading.data.repo.CardRepositoryImpl
import dev.flecart.reading.data.repo.MapLexicon
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.model.CardType
import dev.flecart.reading.model.ProbeResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PureLogicTest {
    @Test fun defaultCardTypes() {
        assertEquals(listOf(CardType.WORD_IN_CONTEXT, CardType.CLOZE, CardType.AUDIO, CardType.MEANING_TO_WORD),
            CardRepositoryImpl.defaultCardTypes("我看书。"))
        assertEquals(listOf(CardType.AUDIO, CardType.MEANING_TO_WORD), CardRepositoryImpl.defaultCardTypes(null))
        assertEquals(listOf(CardType.AUDIO, CardType.MEANING_TO_WORD), CardRepositoryImpl.defaultCardTypes("  "))
    }

    @Test fun hintMapping() {
        assertEquals(NetworkHint.OK, AiGatewayImpl.hintFor(ProbeResult.Ok, false))
        assertEquals(NetworkHint.VPN_OFF, AiGatewayImpl.hintFor(ProbeResult.Unreachable("x"), false))
        assertEquals(NetworkHint.VPN_ON_BUT_UNREACHABLE, AiGatewayImpl.hintFor(ProbeResult.Unreachable("x"), true))
        assertEquals(NetworkHint.AUTH_FAILED, AiGatewayImpl.hintFor(ProbeResult.AuthFailed(403), true))
        assertEquals(NetworkHint.OTHER_ERROR, AiGatewayImpl.hintFor(ProbeResult.BadResponse(500, ""), true))
        // A public server (api.anthropic.com) being unreachable is not a VPN problem.
        assertEquals(NetworkHint.OTHER_ERROR, AiGatewayImpl.hintFor(ProbeResult.Unreachable("x"), false, needsVpn = false))
        assertTrue(AiGatewayImpl.needsVpn("http://axon.home.arpa/anthropic"))
        assertTrue(AiGatewayImpl.needsVpn("http://10.8.0.1:8090/anthropic"))
        assertTrue(AiGatewayImpl.needsVpn("http://192.168.1.5:8090"))
        assertFalse(AiGatewayImpl.needsVpn("https://api.anthropic.com"))
        assertFalse(AiGatewayImpl.needsVpn("http://8.8.8.8:8090"))
    }

    @Test fun mapLexicon() {
        val lex = MapLexicon(mapOf("我们" to 20, "一路顺风" to null))
        assertEquals(4, lex.maxWordLength)
        assertTrue(lex.contains("一路顺风")); assertFalse(lex.contains("我"))
        assertEquals(20, lex.frequencyRank("我们")); assertNull(lex.frequencyRank("一路顺风"))
        assertEquals(0, MapLexicon(emptyMap()).maxWordLength)
    }
}
