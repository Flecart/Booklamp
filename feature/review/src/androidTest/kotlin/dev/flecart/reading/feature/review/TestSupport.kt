package dev.flecart.reading.feature.review

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.Card
import dev.flecart.reading.data.repo.CardRepository
import dev.flecart.reading.ui.Speaker
import dev.flecart.reading.ui.testing.FakeAppGraph

internal class FakeSpeaker(available: Boolean? = true) : Speaker {
    override val available: MutableState<Boolean?> = mutableStateOf(available)
    val spoken = mutableListOf<String>()
    override fun speak(text: String, rate: Float) { spoken += text }
}

/** A FakeAppGraph whose dueCards can be made to fail (FakeAppGraph itself never fails). */
internal class FlakyGraph(val fake: FakeAppGraph) : AppGraph by fake {
    @Volatile var failDueCards = true
    var dueCalls = 0
    override val cards: CardRepository = object : CardRepository by fake.cards {
        override suspend fun dueCards(nowMillis: Long, limit: Int): List<Card> {
            dueCalls++
            if (failDueCards) throw IllegalStateException("database is locked")
            return fake.cards.dueCards(nowMillis, limit)
        }
    }
}
