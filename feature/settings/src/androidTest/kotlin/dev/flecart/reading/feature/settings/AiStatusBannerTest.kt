package dev.flecart.reading.feature.settings

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.model.ProbeResult
import dev.flecart.reading.ui.ShudengTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AiStatusBannerTest {
    @get:Rule val rule = createComposeRule()
    private var status by mutableStateOf<AiStatus?>(null)
    private var retries = 0
    private var vpnOpened = 0

    private fun setBanner(initial: AiStatus?) {
        status = initial
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(LocalVpnSettingsOpener provides { _: Context -> vpnOpened++ }) {
                    AiStatusBanner(status = status, onRetry = { retries++ })
                }
            }
        }
    }

    private fun s(hint: NetworkHint, probe: ProbeResult? = null) = AiStatus(hint, vpnActive = hint != NetworkHint.VPN_OFF, probe = probe)

    private fun assertBanner(text: String, vpn: Boolean, retry: Boolean) {
        rule.onNodeWithTag(Tags.BANNER_TEXT).assertTextEquals(text)
        if (vpn) rule.onNodeWithTag(Tags.BANNER_VPN).assertExists() else rule.onNodeWithTag(Tags.BANNER_VPN).assertDoesNotExist()
        if (retry) rule.onNodeWithTag(Tags.BANNER_RETRY).assertExists() else rule.onNodeWithTag(Tags.BANNER_RETRY).assertDoesNotExist()
    }

    @Test fun rendersEachHint() {
        setBanner(null)
        rule.onNodeWithTag(Tags.BANNER).assertDoesNotExist()

        status = s(NetworkHint.OK, ProbeResult.Ok); rule.waitForIdle()
        rule.onNodeWithTag(Tags.BANNER).assertDoesNotExist()

        status = s(NetworkHint.VPN_OFF, ProbeResult.Unreachable("timeout")); rule.waitForIdle()
        assertBanner("AxonHub not reachable – turn on your VPN", vpn = true, retry = true)

        status = s(NetworkHint.VPN_ON_BUT_UNREACHABLE, ProbeResult.Unreachable("timeout")); rule.waitForIdle()
        assertBanner("VPN is on but AxonHub is unreachable – check the URL", vpn = false, retry = true)

        status = s(NetworkHint.AUTH_FAILED, ProbeResult.AuthFailed(401)); rule.waitForIdle()
        assertBanner("AxonHub rejected the API key – check Settings", vpn = false, retry = false)

        status = s(NetworkHint.NOT_CONFIGURED); rule.waitForIdle()
        assertBanner("Set up AI in Settings", vpn = false, retry = false)

        status = s(NetworkHint.OTHER_ERROR, ProbeResult.BadResponse(502, "bad gateway")); rule.waitForIdle()
        assertBanner("AI check failed: HTTP 502: bad gateway", vpn = false, retry = true)

        status = s(NetworkHint.OTHER_ERROR, null); rule.waitForIdle()
        assertBanner("AI check failed: no response", vpn = false, retry = true)

        status = s(NetworkHint.OK, ProbeResult.Ok); rule.waitForIdle()
        rule.onNodeWithTag(Tags.BANNER).assertDoesNotExist()
    }

    @Test fun retryCallsOnRetry() {
        setBanner(s(NetworkHint.VPN_ON_BUT_UNREACHABLE, ProbeResult.Unreachable("x")))
        rule.onNodeWithTag(Tags.BANNER_RETRY).performClick()
        rule.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun vpnButtonFiresOpener() {
        setBanner(s(NetworkHint.VPN_OFF, ProbeResult.Unreachable("x")))
        rule.onNodeWithTag(Tags.BANNER_VPN).performClick()
        rule.runOnIdle { assertEquals(1, vpnOpened); assertEquals(0, retries) }
    }
}
