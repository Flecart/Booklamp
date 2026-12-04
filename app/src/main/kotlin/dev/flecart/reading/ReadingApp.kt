package dev.flecart.reading

import android.app.Application
import dev.flecart.reading.data.DataModule
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.AppGraphProvider

class ReadingApp : Application(), AppGraphProvider {
    override val graph: AppGraph by lazy { DataModule.create(this) }
}
