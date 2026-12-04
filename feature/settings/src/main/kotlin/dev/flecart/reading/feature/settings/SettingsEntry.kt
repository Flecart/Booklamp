package dev.flecart.reading.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.ui.LocalAppGraph

/** CONTRACT (frozen entry point): AxonHub base URL, API key, model, max tokens, "Test connection".
 *  Wave 3: [onRedoPlacement] opens the vocabulary placement check; backup export/import live here too. */
@Composable
fun SettingsScreen(onRedoPlacement: () -> Unit = {}) {
    val context = LocalContext.current
    val opener = LocalVpnSettingsOpener.current
    SettingsContent(graph = LocalAppGraph.current, onOpenVpn = { opener(context) }, onRedoPlacement = onRedoPlacement)
}

/**
 * CONTRACT (frozen): reusable banner other features show before/around AI actions.
 * VPN_OFF -> "AxonHub not reachable – turn on your VPN" + button opening Settings.ACTION_VPN_SETTINGS.
 * VPN_ON_BUT_UNREACHABLE -> "VPN is on but AxonHub is unreachable – check the URL". AUTH_FAILED -> "AxonHub rejected the API key – check Settings".
 * NOT_CONFIGURED -> "Set up AI in Settings". OK -> renders nothing.
 */
@Composable
fun AiStatusBanner(status: AiStatus?, onRetry: () -> Unit) {
    val context = LocalContext.current
    val opener = LocalVpnSettingsOpener.current
    AiStatusBannerContent(status = status, onRetry = onRetry, onOpenVpn = { opener(context) })
}
