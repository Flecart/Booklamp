package dev.flecart.reading.feature.settings

import dev.flecart.reading.ui.ReaderPrefs
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import dev.flecart.reading.data.repo.BackupRepository
import kotlinx.coroutines.CompletableDeferred
import java.io.InputStream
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
import androidx.compose.ui.test.hasText
import dev.flecart.reading.data.repo.AiGateway
import dev.flecart.reading.data.repo.AiSettingsRepository
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.AppGraph
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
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

    private var redoCalls = 0
    private var restarts = 0

    private fun setScreen(graph: AppGraph = fake, streams: BackupStreams? = null) {
        rule.setContent { Screen(graph, streams) }
    }

    @Composable
    private fun Screen(graph: AppGraph, streams: BackupStreams?) {
        ShudengTheme(dark = false) {
            CompositionLocalProvider(
                LocalAppGraph provides graph,
                LocalVpnSettingsOpener provides { _: Context -> vpnOpened++ },
                LocalBackupStreams provides streams,
                LocalAppRestarter provides { _: Context -> restarts++ },
            ) { SettingsScreen(onRedoPlacement = { redoCalls++ }) }
        }
    }

    /** A graph whose backup import blocks until [gate] completes, to act while "Restoring backup…" is showing. */
    private class GatedBackup(val gate: CompletableDeferred<Unit> = CompletableDeferred()) : BackupRepository {
        @Volatile var imported = 0
        override suspend fun export(out: java.io.OutputStream) = Unit
        override suspend fun import(input: InputStream) { gate.await(); input.readBytes(); imported++ }
    }

    private fun gatedGraph(backup: GatedBackup): AppGraph = object : AppGraph by fake {
        override val backup: BackupRepository = backup
    }

    private val validStreams = BackupStreams(openExport = { error("unused") }, openImport = { ByteArrayInputStream("fake-backup".toByteArray()) })

    private fun startRestore() {
        rule.onNodeWithTag(Tags.RESTORE).performScrollTo().performClick()
        rule.onNodeWithTag(Tags.RESTORE_CONFIRM).performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists(Tags.BACKUP_PROGRESS) }
    }

    /** FakeAppGraph.ai is an anonymous object; read its recorded probe config reflectively. */
    private fun lastProbedConfig(): AiConfig? {
        val m = fake.ai.javaClass.getDeclaredMethod("getLastProbedConfig").apply { isAccessible = true }
        return m.invoke(fake.ai) as AiConfig?
    }

    @Test fun profilesSaveAndSwitch() {
        setScreen()
        // First profile: AxonHub with its key.
        rule.onNodeWithTag(Tags.API_KEY).performTextInput("axon-key")
        rule.onNodeWithTag(Tags.SAVE_PROFILE).performScrollTo().performClick()
        rule.onNodeWithTag(Tags.PROFILE_NAME).assertTextContains("AxonHub")
        rule.onNodeWithTag(Tags.PROFILE_NAME_OK).performClick()
        rule.waitUntil(5_000) { fake.aiProfiles.value.active == "AxonHub" }

        // Second profile: the public API, named in the dialog.
        rule.onNodeWithTag(Tags.ANTHROPIC_URL).performScrollTo().performClick()
        rule.onNodeWithTag(Tags.API_KEY).performTextInput("public-key")
        rule.onNodeWithTag(Tags.SAVE_PROFILE).performScrollTo().performClick()
        rule.onNodeWithTag(Tags.PROFILE_NAME).performTextClearance()
        rule.onNodeWithTag(Tags.PROFILE_NAME).performTextInput("Public")
        rule.onNodeWithTag(Tags.PROFILE_NAME_OK).performClick()
        rule.waitUntil(5_000) { fake.aiProfiles.value.active == "Public" }
        assertEquals("https://api.anthropic.com", fake.aiConfig.value?.baseUrl)
        assertEquals("public-key", fake.aiConfig.value?.apiKey)

        // Tapping the first chip switches back and refills the form.
        rule.onNodeWithTag(Tags.profile("AxonHub")).performScrollTo().performClick()
        rule.waitUntil(5_000) { fake.aiConfig.value?.apiKey == "axon-key" }
        rule.onNodeWithTag(Tags.BASE_URL).assertTextContains(DEFAULT_BASE_URL)
        assertEquals(listOf("AxonHub", "Public"), fake.aiProfiles.value.names)
    }

    @Test fun savePersistsConfig() {
        setScreen()
        rule.onNodeWithTag(Tags.BASE_URL).performTextClearance()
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
        AiStatus(NetworkHint.AUTH_FAILED, vpnActive = true, probe = ProbeResult.AuthFailed(401)) to AiText.SETTINGS_AUTH_FAILED,
        AiStatus(NetworkHint.NOT_CONFIGURED, vpnActive = false, probe = null) to AiText.SETTINGS_NOT_CONFIGURED,
        AiStatus(NetworkHint.OTHER_ERROR, vpnActive = true, probe = ProbeResult.BadResponse(500, "boom")) to "${AiText.OTHER_ERROR}: HTTP 500: boom",
        AiStatus(NetworkHint.OTHER_ERROR, vpnActive = false, probe = ProbeResult.Unreachable("timeout")) to "${AiText.UNREACHABLE}: timeout",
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
            hintDetail(status)?.let { rule.onNodeWithTag(Tags.TEST_DETAIL).assertTextContains(it) }
        }
    }

    @Test fun prefillsDefaultsWhenNothingSaved() {
        setScreen()
        rule.waitForIdle()
        rule.onNodeWithTag(Tags.BASE_URL).assertTextContains(DEFAULT_BASE_URL)
        rule.onNodeWithTag(Tags.MODEL).assertTextContains(DEFAULT_MODEL)
        rule.onNodeWithTag(Tags.EMULATOR_URL).performScrollTo().performClick()
        rule.onNodeWithTag(Tags.BASE_URL).assertTextContains(EMULATOR_BASE_URL)
    }

    @Test fun testConnectionProbesCurrentFormValues() {
        fake.aiConfig.value = AiConfig("http://saved:8090/anthropic", "sk-saved", "claude-sonnet-5-5", 1024)
        fake.aiStatus = AiStatus(NetworkHint.OK, vpnActive = true, probe = ProbeResult.Ok)
        setScreen()
        rule.waitForIdle()
        rule.onNodeWithTag(Tags.BASE_URL).performTextClearance()
        rule.onNodeWithTag(Tags.BASE_URL).performTextInput("http://typed:8090/anthropic")
        rule.onNodeWithTag(Tags.API_KEY).performTextInput("sk-typed")
        rule.onNodeWithTag(Tags.TEST).performScrollTo().performClick()
        rule.waitUntil(3_000) { lastProbedConfig() != null }
        assertEquals(AiConfig("http://typed:8090/anthropic", "sk-typed", "claude-sonnet-5-5", 1024), lastProbedConfig())
        // Unsaved: the stored config is untouched.
        assertEquals("http://saved:8090/anthropic", fake.aiConfig.value?.baseUrl)
        rule.onNodeWithTag(Tags.TEST_RESULT).assertTextContains(AiText.OK)
    }

    @Test fun testConnectionExceptionIsShown() {
        val throwing = object : AppGraph by fake {
            override val ai = object : AiGateway by fake.ai {
                override suspend fun status(config: AiConfig?): AiStatus = throw IllegalStateException("kaboom")
            }
        }
        setScreen(throwing)
        rule.onNodeWithTag(Tags.TEST).performScrollTo().performClick()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists(Tags.TEST_RESULT) }
        rule.onNodeWithTag(Tags.TEST_RESULT).assertTextContains("${AiText.OTHER_ERROR}: kaboom")
    }

    @Test fun saveExceptionIsShown() {
        val throwing = object : AppGraph by fake {
            override val aiSettings = object : AiSettingsRepository by fake.aiSettings {
                override suspend fun save(config: AiConfig) = throw java.io.IOException("disk full")
            }
        }
        setScreen(throwing)
        rule.onNodeWithTag(Tags.API_KEY).performTextInput("sk-secret")
        rule.onNodeWithTag(Tags.SAVE).performScrollTo().performClick()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists(Tags.SAVE_ERROR) }
        rule.onNodeWithTag(Tags.SAVE_ERROR).assertTextContains("disk full", substring = true)
    }

    @Test fun exportWritesBackupAndShowsSnackbar() {
        val out = ByteArrayOutputStream()
        setScreen(streams = BackupStreams(openExport = { out }, openImport = { error("unused") }))
        rule.onNodeWithTag(Tags.EXPORT).performScrollTo().performClick()
        rule.waitUntil(5_000) { fake.exported == 1 }
        rule.waitUntil(5_000) { rule.onAllNodes(hasText(BackupText.EXPORTED)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("fake-backup", out.toByteArray().decodeToString())
        rule.onNodeWithTag(Tags.BACKUP_ERROR).assertDoesNotExist()
    }

    @Test fun backupFileNameHasDate() {
        val cal = java.util.Calendar.getInstance().apply { set(2026, java.util.Calendar.DECEMBER, 4) }
        assertEquals("shudeng-backup-20261204.zip", backupFileName(cal.time))
    }

    @Test fun restoreInvalidStreamShowsError() {
        setScreen(streams = BackupStreams(openExport = { error("unused") }, openImport = { ByteArrayInputStream("junk".toByteArray()) }))
        rule.onNodeWithTag(Tags.RESTORE).performScrollTo().performClick()
        rule.onNodeWithText(BackupText.CONFIRM_TEXT).assertIsDisplayed()
        rule.onNodeWithTag(Tags.RESTORE_CONFIRM).performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists(Tags.BACKUP_ERROR) }
        rule.onNodeWithTag(Tags.BACKUP_ERROR).assertTextContains(BackupText.NOT_A_BACKUP, substring = true)
        assertEquals(0, fake.imported)
        rule.runOnIdle { assertEquals(0, restarts) }
        rule.onNodeWithTag(Tags.RESTORE).assertIsEnabled()
    }

    @Test fun restoreValidBackupRestartsAutomatically() {
        setScreen(streams = validStreams)
        rule.onNodeWithTag(Tags.RESTORE).performScrollTo().performClick()
        rule.onNodeWithTag(Tags.RESTORE_CONFIRM).performClick()
        rule.waitUntil(5_000) { fake.imported == 1 }
        rule.waitUntil(5_000) { restarts == 1 }
    }

    /** Leaving Settings (back) mid-restore must not lose the restart: the DB is already closed by then. */
    @Test fun leavingSettingsMidRestoreStillRestarts() {
        val backup = GatedBackup()
        val graph = gatedGraph(backup)
        var shown by mutableStateOf(true)
        rule.setContent { if (shown) Screen(graph, validStreams) }
        startRestore()
        shown = false
        rule.waitForIdle()
        rule.onNodeWithTag(Tags.BACKUP_PROGRESS).assertDoesNotExist()
        backup.gate.complete(Unit)
        rule.waitUntil(5_000) { restarts == 1 }
        assertEquals(1, backup.imported)
    }

    /** Activity recreation (rotation, dark mode, fold) mid-restore keeps the progress and still restarts. */
    @Test fun recreationMidRestoreKeepsProgressAndRestarts() {
        val backup = GatedBackup()
        val graph = gatedGraph(backup)
        val restoration = StateRestorationTester(rule)
        restoration.setContent { Screen(graph, validStreams) }
        startRestore()
        restoration.emulateSavedInstanceStateRestore()
        rule.onNodeWithTag(Tags.BACKUP_PROGRESS).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(BackupText.RESTORING).assertIsDisplayed()
        rule.onNodeWithTag(Tags.RESTORE).assertIsNotEnabled()
        rule.onNodeWithTag(Tags.EXPORT).assertIsNotEnabled()
        assertEquals(0, restarts)
        backup.gate.complete(Unit)
        rule.waitUntil(5_000) { restarts == 1 }
    }

    @Test fun restoreCancelDoesNothing() {
        setScreen(streams = BackupStreams(openExport = { error("unused") }, openImport = { ByteArrayInputStream("fake-backup".toByteArray()) }))
        rule.onNodeWithTag(Tags.RESTORE).performScrollTo().performClick()
        rule.onNodeWithText(BackupText.CANCEL).performClick()
        rule.waitForIdle()
        assertEquals(0, fake.imported)
        rule.onNodeWithText(BackupText.CONFIRM_TEXT).assertDoesNotExist()
    }

    @Test fun redoPlacementCallsCallback() {
        setScreen()
        rule.onNodeWithTag(Tags.REDO_PLACEMENT).performScrollTo().performClick()
        rule.runOnIdle { assertEquals(1, redoCalls) }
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

    @Test fun aboutShowsLicensesAndCredits() {
        setScreen()
        listOf(
            "About & licenses · 关于",
            "Source code · Apache License 2.0",
            "CC-CEDICT · CC BY-SA 4.0",
            "mdbg.net/chinese/dictionary?page=cc-cedict",
            "CC BY-SA 4.0 license text",
            "complete-hsk-vocabulary · MIT",
            "jieba dict.txt · MIT",
            "chinese-xinhua idiom.json · MIT",
            "FSRS · MIT",
        ).forEach { rule.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
        rule.onNodeWithTag(Tags.VERSION).performScrollTo().assertTextContains("Version", substring = true)
    }
}

private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagExists(tag: String) =
    onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
