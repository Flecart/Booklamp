package dev.flecart.reading.ui

import androidx.compose.runtime.staticCompositionLocalOf
import dev.flecart.reading.data.repo.AppGraph

/**
 * CONTRACT: how feature UI gets repositories. :app provides the real graph; androidTests provide
 * dev.flecart.reading.ui.testing.FakeAppGraph via CompositionLocalProvider(LocalAppGraph provides fake).
 * Never cast the Application in feature code.
 */
val LocalAppGraph = staticCompositionLocalOf<AppGraph> { error("LocalAppGraph not provided") }
