package dev.flecart.reading.feature.settings

import dev.flecart.reading.ui.ReaderPrefs
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.model.AiConfig
import dev.flecart.reading.model.ProbeResult
import dev.flecart.reading.ui.LocalAppGraph
import dev.flecart.reading.ui.ShudengTheme
import dev.flecart.reading.ui.testing.FakeAppGraph
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsScreenTest {
    @get:Rule val rule = createComposeRule()
    private val fake = FakeAppGraph()
    private var vpnOpened = 0
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun clearPrefs() {
        ReaderPrefs.prefs(context).edit().clear().commit()
    }

    private fun setScreen() {
        rule.setContent {
            ShudengTheme(dark = false) {
                CompositionLocalProvider(
                    LocalAppGraph provides fake,
                    LocalVpnSettingsOpener provides { _: Context -> vpnOpened++ },
                ) { SettingsScreen() }
            }
        }
    }

    @Test fun savePersistsConfig() {
        setScreen()
        rule.onNodeWithTag(Tags.BASE_URL).performTextInput("http://10.0.0.5:8090/anthropic")
        rule.onNodeWithTag(Tags.API_KEY).performTextInput("sk-secret")
        rule.onNodeWithTag(Tags.MAX_TOKENS).performTextClearance()
        rule.onNodeWithTag(Tags.MAX_TOKENS).performTextInput("2048")
        rule.onNodeWithTag(Tags.SAVE).performScrollTo().performClick()
        rule.waitUntil(3_000) { fake.aiConfig.value != null }
        assertEquals(AiConfig("http://10.0.0.5:8090/anthropic", "sk-secret", "claude-sonnet-5-5", 2048), fake.aiConfig.value)
        rule.onNodeWithTag(Tags.KEY_SAVED, useUnmergedTree = true).assertExists()
        rule.onNodeWithTag(Tags.API_KEY).assertTextContains("•••• saved", substring = true)
    }

    @Test fun storedKeyNotPrefilledAndKeptOnBlankSave() {
        fake.aiConfig.value = AiConfig("http://host:8090/anthropic", "sk-old", "claude-sonnet-5-5", 1024)
        setScreen()
        rule.waitForIdle()
        rule.onNodeWithTag(Tags.BASE_URL).assertTextContains("http://host:8090/anthropic")
        rule.onNodeWithTag(Tags.KEY_SAVED, useUnmergedTree = true).assertExists()
        rule.onNodeWithText("sk-old", substring = true).assertDoesNotExist()
        rule.onNodeWithTag(Tags.MODEL).performTextClearance()
        rule.onNodeWithTag(Tags.MODEL).performTextInput("claude-opus-5-5")
        rule.onNodeWithTag(Tags.SAVE).performScrollTo().performClick()
        rule.waitUntil(3_000) { fake.aiConfig.value?.model == "claude-opus-5-5" }
        assertEquals("sk-old", fake.aiConfig.value?.apiKey)
        assertEquals("http://host:8090/anthropic", fake.aiConfig.value?.baseUrl)
    }

    private val cases = listOf(
        AiStatus(NetworkHint.OK, vpnActive = true, probe = ProbeResult.Ok) to AiText.OK,
        AiStatus(NetworkHint.VPN_OFF, vpnActive = false, probe = ProbeResult.Unreachable("timeout")) to AiText.VPN_OFF,
        AiStatus(NetworkHint.VPN_ON_BUT_UNREACHABLE, vpnActive = true, probe = ProbeResult.Unreachable("timeout")) to AiText.VPN_UNREACHABLE,
        AiStatus(NetworkHint.AUTH_FAILED, vpnActive = true, probe = ProbeResult.AuthFailed(401)) to AiText.AUTH_FAILED,
        AiStatus(NetworkHint.NOT_CONFIGURED, vpnActive = false, probe = null) to AiText.NOT_CONFIGURED,
        AiStatus(NetworkHint.OTHER_ERROR, vpnActive = true, probe = ProbeResult.BadResponse(500, "boom")) to "${AiText.OTHER_ERROR}: HTTP 500: boom",
    )

    @Test fun testConnectionShowsMessageForEachHint() {
        setScreen()
        for ((status, expected) in cases) {
            fake.aiStatus = status
            rule.onNodeWithTag(Tags.TEST).performScrollTo().performClick()
            rule.waitUntil(3_000) {
                rule.onAllNodesWithTagExists(Tags.TEST_RESULT) &&
                    runCatching { rule.onNodeWithTag(Tags.TEST_RESULT).assertTextContains(expected); true }.getOrDefault(false)
            }
            rule.onNodeWithTag(Tags.TEST_RESULT).assertTextContains(expected)
            rule.onNodeWithTag(Tags.TEST_VPN).assertTextContains(if (status.vpnActive) AiText.VPN_ACTIVE else AiText.VPN_INACTIVE)
        }
    }

    @Test fun vpnButtonUsesSeam() {
        setScreen()
        rule.onNodeWithText(AiText.EXPLAINER).performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag(Tags.VPN_BUTTON).performScrollTo().performClick()
        rule.runOnIdle { assertEquals(1, vpnOpened) }
    }

    @Test fun readerPrefsDefaultsAndPinyinToggle() {
        assertEquals(ReaderPrefs.Values(20, false), ReaderPrefs.read(context))
        setScreen()
        rule.onNodeWithTag(Tags.FONT_VALUE).performScrollTo().assertTextContains("20 sp")
        rule.onNodeWithTag(Tags.PINYIN_SWITCH).performScrollTo().performClick()
        rule.runOnIdle { assertEquals(true, ReaderPrefs.read(context).pinyinUnknown) }
        rule.onNodeWithTag(Tags.FONT_SLIDER).performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(24f) }
        rule.onNodeWithTag(Tags.FONT_VALUE).assertTextContains("24 sp")
        rule.runOnIdle { assertEquals(24, ReaderPrefs.fontSp(context)) }
    }

    @Test fun aboutShowsCredits() {
        setScreen()
        rule.onNodeWithText("CC-CEDICT · CC BY-SA 4.0").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("FSRS · MIT").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag(Tags.VERSION).performScrollTo().assertTextContains("Version", substring = true)
    }
}

private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagExists(tag: String) =
    onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
