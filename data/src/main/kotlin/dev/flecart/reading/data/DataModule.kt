package dev.flecart.reading.data

import android.content.Context
import dev.flecart.reading.data.repo.AppGraph

/** CONTRACT (frozen): builds the real graph (Room DB "reading.db", cedict.db asset, Keystore-backed settings). */
object DataModule {
    fun create(context: Context): AppGraph = TODO("Wave 1: :data agent")
}
