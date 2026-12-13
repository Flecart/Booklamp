package dev.flecart.reading.feature.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.model.ProbeResult
import dev.flecart.reading.ui.Brand

/** User-facing strings for AI connectivity. Shared by the banner, the settings screen and the tests. */
internal object AiText {
    const val OK = "Connected – the AI server is reachable"
    const val VPN_OFF = "AI server not reachable – turn on your VPN"
    const val VPN_UNREACHABLE = "VPN is on but the AI server is unreachable – check the URL"
    const val AUTH_FAILED = "The AI server rejected the API key – check Settings"
    const val NOT_CONFIGURED = "Set up AI in Settings"
    const val OTHER_ERROR = "AI check failed"
    const val UNREACHABLE = "AI server not reachable"
    const val OPEN_VPN = "Open VPN settings"
    const val RETRY = "Retry"
    const val VPN_ACTIVE = "VPN: active"
    const val VPN_INACTIVE = "VPN: not active"
    const val EXPLAINER = "AxonHub is reached through your VPN. Turn the VPN on before using AI features."

    // Settings-screen wording ("check Settings" makes no sense when you're already there).
    const val SETTINGS_NOT_CONFIGURED = "Enter the base URL and API key above, then test again"
    const val SETTINGS_AUTH_FAILED = "AxonHub rejected the API key – check the key above"
}

internal object Tags {
    const val PROFILES = "settings_ai_profiles"
    const val SAVE_PROFILE = "settings_ai_save_profile"
    const val DELETE_PROFILE = "settings_ai_delete_profile"
    const val PROFILE_NAME = "settings_ai_profile_name"
    const val PROFILE_NAME_OK = "settings_ai_profile_name_ok"
    const val ANTHROPIC_URL = "settings_ai_anthropic_url"
    fun profile(name: String) = "settings_ai_profile:$name"
    const val BANNER = "ai_banner"
    const val BANNER_TEXT = "ai_banner_text"
    const val BANNER_DETAIL = "ai_banner_detail"
    const val TEST_DETAIL = "settings_test_detail"
    const val BANNER_VPN = "ai_banner_vpn"
    const val BANNER_RETRY = "ai_banner_retry"
    const val BASE_URL = "settings_base_url"
    const val API_KEY = "settings_api_key"
    const val API_KEY_TOGGLE = "settings_api_key_toggle"
    const val KEY_SAVED = "settings_key_saved"
    const val MODEL = "settings_model"
    const val MAX_TOKENS = "settings_max_tokens"
    const val SAVE = "settings_save"
    const val SAVED_NOTE = "settings_saved_note"
    const val TEST = "settings_test"
    const val TEST_RESULT = "settings_test_result"
    const val TEST_VPN = "settings_test_vpn"
    const val SAVE_ERROR = "settings_save_error"
    const val EMULATOR_URL = "settings_emulator_url"
    const val EXPORT = "settings_export"
    const val RESTORE = "settings_restore"
    const val BACKUP_PROGRESS = "settings_backup_progress"
    const val BACKUP_ERROR = "settings_backup_error"
    const val RESTORE_CONFIRM = "settings_restore_confirm"
    const val AUTO_BACKUPS = "settings_auto_backups"
    fun autoBackup(i: Int) = "settings_auto_backup_$i"
    const val REDO_PLACEMENT = "settings_redo_placement"
    const val VPN_BUTTON = "settings_vpn_button"
    const val FONT_SLIDER = "settings_font_slider"
    const val FONT_VALUE = "settings_font_value"
    const val PINYIN_SWITCH = "settings_pinyin_switch"
    const val VERSION = "settings_version"
    const val LIST = "settings_list"
}

/** Short human text for a probe result (used for OTHER_ERROR). */
internal fun probeMessage(probe: ProbeResult?): String = when (probe) {
    null -> "no response"
    ProbeResult.Ok -> "ok"
    is ProbeResult.Unreachable -> probe.reason.ifBlank { "unreachable" }.take(200)
    is ProbeResult.AuthFailed -> "HTTP ${probe.httpCode}"
    is ProbeResult.BadResponse -> {
        val body = probe.body.replace(Regex("\\s+"), " ").trim()
        if (body.isEmpty()) "HTTP ${probe.httpCode}" else "HTTP ${probe.httpCode}: ${body.take(60)}${if (body.length > 60) "…" else ""}"
    }
}

internal fun hintMessage(status: AiStatus): String = when (status.hint) {
    NetworkHint.OK -> AiText.OK
    NetworkHint.VPN_OFF -> AiText.VPN_OFF
    NetworkHint.VPN_ON_BUT_UNREACHABLE -> AiText.VPN_UNREACHABLE
    NetworkHint.AUTH_FAILED -> AiText.AUTH_FAILED
    NetworkHint.NOT_CONFIGURED -> AiText.NOT_CONFIGURED
    NetworkHint.OTHER_ERROR ->
        "${if (status.probe is ProbeResult.Unreachable) AiText.UNREACHABLE else AiText.OTHER_ERROR}: ${probeMessage(status.probe)}"
}

/** Why the VPN hints were given: the failed check's own reason (DNS, timeout, refused…), else null. */
internal fun hintDetail(status: AiStatus): String? =
    (status.probe as? ProbeResult.Unreachable)?.takeIf { status.hint == NetworkHint.VPN_OFF || status.hint == NetworkHint.VPN_ON_BUT_UNREACHABLE }
        ?.let { probeMessage(it) }

/** Test-connection result text on the Settings screen (differs from the banner for setup-related hints). */
internal fun settingsHintMessage(status: AiStatus): String = when (status.hint) {
    NetworkHint.NOT_CONFIGURED -> AiText.SETTINGS_NOT_CONFIGURED
    NetworkHint.AUTH_FAILED -> AiText.SETTINGS_AUTH_FAILED
    else -> hintMessage(status)
}

internal fun hintIcon(hint: NetworkHint): ImageVector = when (hint) {
    NetworkHint.OK -> Icons.Filled.CheckCircle
    NetworkHint.VPN_OFF, NetworkHint.VPN_ON_BUT_UNREACHABLE -> Icons.Filled.Warning
    NetworkHint.AUTH_FAILED -> Icons.Filled.Lock
    NetworkHint.NOT_CONFIGURED -> Icons.Filled.Settings
    NetworkHint.OTHER_ERROR -> Icons.Filled.Info
}

@Composable
internal fun hintColor(hint: NetworkHint): Color = when (hint) {
    NetworkHint.OK -> MaterialTheme.colorScheme.primary
    NetworkHint.VPN_OFF -> Brand.Flame
    NetworkHint.NOT_CONFIGURED -> MaterialTheme.colorScheme.onSurfaceVariant
    else -> Brand.Seal
}

internal fun hintShowsRetry(hint: NetworkHint) =
    hint == NetworkHint.VPN_OFF || hint == NetworkHint.VPN_ON_BUT_UNREACHABLE || hint == NetworkHint.OTHER_ERROR

/**
 * Opens the system VPN settings, falling back to wireless settings when no activity handles it.
 * try/catch instead of resolveActivity: package visibility (API 30+) makes resolveActivity unreliable.
 */
fun openVpnSettings(context: Context) {
    if (!openVpnSettings { context.startActivity(it) }) {
        Toast.makeText(context, "Couldn't open system settings – open your VPN app directly", Toast.LENGTH_LONG).show()
    }
}

/** Returns false when no settings screen could be opened at all (never throws ActivityNotFoundException). */
internal fun openVpnSettings(start: (Intent) -> Unit): Boolean {
    val actions = listOf(Settings.ACTION_VPN_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS, Settings.ACTION_SETTINGS)
    for (action in actions) {
        try {
            start(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true
        } catch (_: ActivityNotFoundException) {
            // try the next, more generic screen
        }
    }
    return false
}

/** Test seam: what "Open VPN settings" does. Tests provide a recording lambda instead of firing a real intent. */
internal val LocalVpnSettingsOpener = staticCompositionLocalOf<(Context) -> Unit> { ::openVpnSettings }

@Composable
internal fun AiStatusBannerContent(status: AiStatus?, onRetry: () -> Unit, onOpenVpn: () -> Unit, modifier: Modifier = Modifier) {
    if (status == null || status.hint == NetworkHint.OK) return
    val hint = status.hint
    val accent = hintColor(hint)
    Card(
        modifier = modifier.fillMaxWidth().testTag(Tags.BANNER),
        colors = CardDefaults.cardColors(
            containerColor = if (hint == NetworkHint.VPN_OFF) Brand.Flame.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(hintIcon(hint), contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    hintMessage(status),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).testTag(Tags.BANNER_TEXT),
                )
            }
            hintDetail(status)?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 30.dp, top = 2.dp).testTag(Tags.BANNER_DETAIL),
                )
            }
            val showVpn = hint == NetworkHint.VPN_OFF
            val showRetry = hintShowsRetry(hint)
            if (showVpn || showRetry) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    if (showRetry) TextButton(onClick = onRetry, modifier = Modifier.testTag(Tags.BANNER_RETRY)) { Text(AiText.RETRY) }
                    if (showVpn) {
                        Spacer(Modifier.width(4.dp))
                        FilledTonalButton(onClick = onOpenVpn, modifier = Modifier.testTag(Tags.BANNER_VPN)) { Text(AiText.OPEN_VPN) }
                    }
                }
            } else {
                Spacer(Modifier.size(8.dp))
            }
        }
    }
}
