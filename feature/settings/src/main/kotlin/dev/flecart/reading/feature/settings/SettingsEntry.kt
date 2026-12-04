package dev.flecart.reading.feature.settings

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import dev.flecart.reading.data.repo.AiStatus

/** CONTRACT (frozen entry point): AxonHub base URL, API key, model, max tokens, "Test connection". */
@Composable
fun SettingsScreen() { Text("Settings (Wave 2)") }

/**
 * CONTRACT (frozen): reusable banner other features show before/around AI actions.
 * VPN_OFF -> "AxonHub not reachable – turn on your VPN" + button opening Settings.ACTION_VPN_SETTINGS.
 * VPN_ON_BUT_UNREACHABLE -> "VPN is on but AxonHub is unreachable – check URL". AUTH_FAILED -> "check API key".
 * NOT_CONFIGURED -> "Set up AI in Settings". OK -> renders nothing.
 */
@Composable
fun AiStatusBanner(status: AiStatus?, onRetry: () -> Unit) { }
