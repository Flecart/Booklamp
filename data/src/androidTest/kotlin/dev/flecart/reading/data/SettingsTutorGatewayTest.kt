package dev.flecart.reading.data

import dev.flecart.reading.data.repo.AiProfiles
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flecart.reading.data.db.AppDatabase
import dev.flecart.reading.data.repo.AiBackend
import dev.flecart.reading.data.repo.AiGatewayImpl
import dev.flecart.reading.data.repo.AiSettingsRepositoryImpl
import dev.flecart.reading.data.repo.KeystoreCipher
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.data.repo.TutorRepositoryImpl
import dev.flecart.reading.model.AiConfig
import dev.flecart.reading.model.ChatMessage
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.ProbeResult
import dev.flecart.reading.model.SkillMap
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@RunWith(AndroidJUnit4::class)
class SettingsTutorGatewayTest {
    private val alias = "test_alias_${System.nanoTime()}"
    private val cipher = KeystoreCipher(alias)
    private val prefsName = "test_prefs_${System.nanoTime()}"
    private val prefs get() = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    private lateinit var db: AppDatabase

    @Before fun setUp() { db = inMemoryDb() }
    @After fun tearDown() {
        db.close(); cipher.deleteKey(); prefs.edit().clear().commit(); context.deleteSharedPreferences(prefsName)
    }

    @Test fun keystoreRoundTrip() {
        val secret = "sk-ant-测试-key-123"
        val a = cipher.encrypt(secret)
        val b = cipher.encrypt(secret)
        assertNotEquals("fresh IV per encryption", a, b)
        assertFalse(a.contains("sk-ant"))
        assertEquals(secret, cipher.decrypt(a))
        assertEquals(secret, cipher.decrypt(b))
        assertEquals("", cipher.decrypt(cipher.encrypt("")))
    }

    @Test fun settingsSaveAndFlow() = runTest {
        val repo = AiSettingsRepositoryImpl(prefs, cipher)
        assertNull(repo.config().first())
        val cfg = AiConfig(baseUrl = "http://10.0.0.5:8090/anthropic", apiKey = "secret-key", model = "claude-x", maxTokens = 512)
        val emissions = async(Dispatchers.Default) { withTimeout(5000) { repo.config().take(2).toList() } }
        withContext(Dispatchers.Default) { Thread.sleep(300) }
        repo.save(cfg)
        assertEquals(listOf(null, cfg), emissions.await())
        assertEquals(cfg, repo.config().first())
        val stored = prefs.all.values.joinToString()
        assertFalse("API key must not be stored in plain text", stored.contains("secret-key"))
    }

    @Test fun profilesSaveSwitchAndDelete() = runTest {
        val repo = AiSettingsRepositoryImpl(prefs, cipher)
        val axon = AiConfig(baseUrl = "https://axon.home.arpa/anthropic", apiKey = "axon-key", model = "claude-a", maxTokens = 1024)
        val public = AiConfig(baseUrl = "https://api.anthropic.com", apiKey = "public-key", model = "claude-b", maxTokens = 2048)
        assertEquals(AiProfiles(), repo.profiles().first())

        repo.saveProfile("AxonHub", axon)
        repo.saveProfile(" Anthropic API ", public)
        assertEquals(AiProfiles(listOf("AxonHub", "Anthropic API"), "Anthropic API"), repo.profiles().first())
        assertEquals(public, repo.config().first())

        repo.activate("AxonHub")
        assertEquals(axon, repo.config().first())
        assertEquals("AxonHub", repo.profiles().first().active)

        // Save edits the active profile too.
        val edited = axon.copy(model = "claude-c")
        repo.save(edited)
        repo.activate("Anthropic API")
        repo.activate("AxonHub")
        assertEquals(edited, repo.config().first())

        // Unknown names are ignored; deleting the active one keeps the current config.
        repo.activate("nope")
        assertEquals(edited, repo.config().first())
        repo.deleteProfile("AxonHub")
        assertEquals(AiProfiles(listOf("Anthropic API"), null), repo.profiles().first())
        assertEquals(edited, repo.config().first())

        val stored = prefs.all.values.joinToString()
        assertFalse(stored.contains("public-key") || stored.contains("axon-key"))
    }

    @Test fun tutorSkillMapDefaultsSaveAndSessions() = runTest {
        val repo = TutorRepositoryImpl(db, prefs) { 42L }
        val def = repo.skillMap()
        assertEquals(8, def.skills.size)
        assertTrue(def.skills.all { it.level == 0 })
        assertEquals(def.skills.map { it.id }.toSet().size, 8)

        val updated = SkillMap(def.skills.map { if (it.id == "ba_bei") it.copy(level = 3, evidence = 2) else it })
        repo.saveSkillMap(updated)
        assertEquals(updated, repo.skillMap())

        val transcript = listOf(ChatMessage(ChatRole.ASSISTANT, "你好！"), ChatMessage(ChatRole.USER, "我昨天去学校了。"))
        val id = repo.saveSession("CHAPTER_TALK", 1, 2, transcript)
        val row = db.tutor().session(id)!!
        assertEquals("CHAPTER_TALK", row.mode); assertEquals(42L, row.createdAtMillis)
        assertEquals(transcript, TutorRepositoryImpl.transcriptFromJson(row.transcriptJson))
        assertEquals(updated, TutorRepositoryImpl.skillMapFromJson(row.skillMapJson!!))
    }

    private class FakeBackend(val probe: ProbeResult) : AiBackend {
        var lastSystem: String? = null
        override suspend fun probe() = probe
        override suspend fun complete(system: String, messages: List<ChatMessage>, onText: ((String) -> Unit)?): Result<String> {
            lastSystem = system; return Result.success("回答")
        }
    }

    @Test fun gatewayMapsProbeResults() = runTest {
        val settings = AiSettingsRepositoryImpl(prefs, cipher)
        var vpn = false
        var backend = FakeBackend(ProbeResult.Ok)
        var clock = 0L
        val gw = AiGatewayImpl(settings, { vpn }, { backend }, now = { clock })

        assertEquals(NetworkHint.NOT_CONFIGURED, gw.status().hint)
        assertTrue(gw.complete("s", emptyList()).isFailure)

        settings.save(AiConfig("http://h.home.arpa/anthropic", "k"))
        settings.config().filterNotNull().first()
        assertEquals(NetworkHint.OK, gw.status().hint)
        assertEquals("回答", gw.complete("sys", emptyList()).getOrThrow())
        assertEquals("sys", backend.lastSystem)

        // A recent OK is reused for AI actions; Test connection (an explicit config) always checks.
        backend = FakeBackend(ProbeResult.Unreachable("timeout"))
        assertEquals(NetworkHint.OK, gw.status().hint)
        assertEquals(NetworkHint.VPN_OFF, gw.status(settings.config().first()).hint)
        clock += 3 * 60_000L
        assertEquals(NetworkHint.VPN_OFF, gw.status().hint)
        vpn = true
        val s = gw.status()
        assertEquals(NetworkHint.VPN_ON_BUT_UNREACHABLE, s.hint); assertTrue(s.vpnActive)
        backend = FakeBackend(ProbeResult.AuthFailed(401))
        assertEquals(NetworkHint.AUTH_FAILED, gw.status().hint)
        backend = FakeBackend(ProbeResult.BadResponse(500, "oops"))
        assertEquals(NetworkHint.OTHER_ERROR, gw.status().hint)
        // A public server that cannot be reached is a network problem, not a VPN one.
        settings.save(AiConfig("https://api.anthropic.com", "k"))
        settings.config().filterNotNull().first { it.baseUrl.startsWith("https") }
        backend = FakeBackend(ProbeResult.Unreachable("timeout"))
        vpn = false
        assertEquals(NetworkHint.OTHER_ERROR, gw.status().hint)
    }

    @Test fun dataModuleCreatesGraph() {
        val graph = DataModule.create(context)
        assertTrue(graph.library is dev.flecart.reading.data.repo.LibraryRepositoryImpl)
        // isVpnActive must not crash (needs ACCESS_NETWORK_STATE from the library manifest).
        AiGatewayImpl.isVpnActive(context)
    }
}
